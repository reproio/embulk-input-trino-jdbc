package com.reproio.embulk.input.trino;

import static com.reproio.embulk.input.trino.PluginTasks.taskOf;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.trino.jdbc.TrinoResultSet;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.embulk.input.jdbc.JdbcInputConnection.BatchSelect;
import org.embulk.input.jdbc.JdbcInputConnection.PreparedQuery;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.trino.TrinoContainer;
import org.testcontainers.utility.DockerImageName;

@Tag("integration")
class TrinoJdbcInputConnectionIntegrationTest {
  private static TrinoContainer trino;

  @BeforeAll
  static void startTrino() throws InterruptedException {
    assumeTrue(DockerClientFactory.instance().isDockerAvailable(), "Docker is not available");
    trino = new TrinoContainer(DockerImageName.parse("trinodb/trino:476"));
    trino.start();
    waitForWorker(Duration.ofSeconds(60));
  }

  // The container is regarded as started before the worker is registered, and queries that scan
  // tables fail with "nodes is empty" until then.
  private static void waitForWorker(Duration timeout) throws InterruptedException {
    long deadline = System.nanoTime() + timeout.toNanos();
    while (true) {
      try (Connection con = connect();
          ResultSet rs =
              con.createStatement()
                  .executeQuery("SELECT sum(extendedprice) FROM tpch.tiny.lineitem")) {
        rs.next();
        return;
      } catch (SQLException e) {
        if (System.nanoTime() - deadline > 0) {
          throw new AssertionError("Trino worker did not become available in " + timeout, e);
        }
        Thread.sleep(500);
      }
    }
  }

  @AfterAll
  static void stopTrino() {
    if (trino != null) {
      trino.stop();
    }
  }

  @Test
  void cancelsRunningQuery() throws Exception {
    // Generating sf1000 lineitem takes far longer than this test. Use sum() instead of count(*)
    // because count(*) is answered from the table statistics without scanning.
    String query = "SELECT sum(extendedprice) FROM tpch.sf1000.lineitem";

    try (Connection monitor = connect();
        TrinoJdbcInputConnection con = new TrinoJdbcInputConnection(connect());
        BatchSelect cursor =
            con.newSelectCursor(new PreparedQuery(query, List.of()), List.of(), 1000, 0)) {
      CompletableFuture<Void> fetching =
          CompletableFuture.runAsync(
              () -> {
                try (ResultSet rs = cursor.fetch()) {
                  rs.next();
                } catch (SQLException e) {
                  throw new RuntimeException(e);
                }
              });

      String queryId = waitForRunning(monitor, con, fetching);

      con.cancelRunningQuery();

      waitForQueryState(monitor, () -> queryId, "FAILED", Duration.ofSeconds(10));
      assertEquals("USER_CANCELED", findQuery(monitor, queryId).get().errorCode());
      assertThrows(ExecutionException.class, () -> fetching.get(10, TimeUnit.SECONDS));
    }
  }

  @Test
  void sendsSourceAndClientTags() throws Exception {
    Properties properties =
        TrinoJdbcInputPlugin.buildProperties(
            taskOf(
                Map.of(
                    "user", "test",
                    "source", "embulk-job-123",
                    "client_tags", List.of("heavy", "daily"))));

    String queryId;
    try (Connection con = DriverManager.getConnection(trino.getJdbcUrl(), properties);
        ResultSet rs = con.createStatement().executeQuery("SELECT 1")) {
      rs.next();
      queryId = rs.unwrap(TrinoResultSet.class).getQueryId();
    }

    JsonNode session = fetchQuerySession(queryId);
    assertEquals("embulk-job-123", session.path("source").asText(), session.toString());
    Set<String> tags = new HashSet<>();
    session.path("clientTags").forEach(tag -> tags.add(tag.asText()));
    assertEquals(Set.of("heavy", "daily"), tags, session.toString());
  }

  // The README suggests limiting the execution time with sessionProperties in options, while
  // socket_timeout limits the run time including the queue wait. Both must reach Trino.
  @Test
  void sendsExecutionTimeLimitAlongWithQueryTimeout() throws Exception {
    Properties properties =
        TrinoJdbcInputPlugin.buildProperties(
            taskOf(
                Map.of(
                    "user",
                    "test",
                    "options",
                    Map.of("sessionProperties", "query_max_execution_time:30m"))));

    String queryId;
    try (TrinoJdbcInputConnection con =
            new TrinoJdbcInputConnection(
                DriverManager.getConnection(trino.getJdbcUrl(), properties));
        BatchSelect cursor =
            con.newSelectCursor(new PreparedQuery("SELECT 1", List.of()), List.of(), 1000, 7200);
        ResultSet rs = cursor.fetch()) {
      rs.next();
      queryId = rs.unwrap(TrinoResultSet.class).getQueryId();
    }

    JsonNode systemProperties = fetchQuerySession(queryId).path("systemProperties");
    assertEquals(
        "30m",
        systemProperties.path("query_max_execution_time").asText(),
        systemProperties.toString());
    assertEquals(
        "7200s", systemProperties.path("query_max_run_time").asText(), systemProperties.toString());
  }

  private static Connection connect() throws SQLException {
    return DriverManager.getConnection(trino.getJdbcUrl(), "test", null);
  }

  // system.runtime.queries has no column for client tags, so read the session from the REST API.
  private static JsonNode fetchQuerySession(String queryId) throws Exception {
    URI queryInfoUrl =
        URI.create(
            String.format(
                "http://%s:%d/v1/query/%s", trino.getHost(), trino.getMappedPort(8080), queryId));
    HttpRequest request =
        HttpRequest.newBuilder(queryInfoUrl)
            .header("X-Trino-User", "test")
            .timeout(Duration.ofSeconds(30))
            .build();
    HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
    assertEquals(200, response.statusCode(), response.body());
    return new ObjectMapper().readTree(response.body()).path("session");
  }

  // Returns the ID of the running query. If the query does not start, attaches the failure of
  // fetching to the assertion error.
  private static String waitForRunning(
      Connection monitor, TrinoJdbcInputConnection con, CompletableFuture<Void> fetching)
      throws SQLException, InterruptedException {
    try {
      // The query ID first points to START TRANSACTION, which is run by the same statement.
      return waitForQueryState(monitor, con::getRunningQueryId, "RUNNING", Duration.ofSeconds(60));
    } catch (AssertionError e) {
      if (fetching.isCompletedExceptionally()) {
        fetching.exceptionally(
            t -> {
              e.addSuppressed(t);
              return null;
            });
      }
      throw e;
    }
  }

  private static String waitForQueryState(
      Connection monitor, Supplier<String> queryIdSupplier, String expectedState, Duration timeout)
      throws SQLException, InterruptedException {
    long deadline = System.nanoTime() + timeout.toNanos();
    String id = null;
    Optional<QueryState> last = Optional.empty();
    while (System.nanoTime() - deadline < 0) {
      id = queryIdSupplier.get();
      if (id != null) {
        last = findQuery(monitor, id);
        if (last.isPresent() && last.get().state().equals(expectedState)) {
          return id;
        }
      }
      Thread.sleep(200);
    }
    throw new AssertionError(
        "Query " + id + " did not become " + expectedState + " in " + timeout + ": " + last);
  }

  private static Optional<QueryState> findQuery(Connection monitor, String queryId)
      throws SQLException {
    String sql = "SELECT state, error_code FROM system.runtime.queries WHERE query_id = ?";
    try (PreparedStatement stmt = monitor.prepareStatement(sql)) {
      stmt.setString(1, queryId);
      try (ResultSet rs = stmt.executeQuery()) {
        if (!rs.next()) {
          return Optional.empty();
        }
        return Optional.of(new QueryState(rs.getString("state"), rs.getString("error_code")));
      }
    }
  }

  private record QueryState(String state, String errorCode) {}
}
