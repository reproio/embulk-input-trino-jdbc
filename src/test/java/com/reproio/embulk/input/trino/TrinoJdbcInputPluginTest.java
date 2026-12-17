package com.reproio.embulk.input.trino;

import static com.reproio.embulk.input.trino.PluginTasks.taskOf;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.reproio.embulk.input.trino.TrinoJdbcInputPlugin.TrinoJdbcPluginTask;
import io.trino.jdbc.$internal.guava.base.CharMatcher;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import org.embulk.config.ConfigException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class TrinoJdbcInputPluginTest {
  // Nothing listens on port 1, so a test that contacts the server fails.
  private static final String UNREACHABLE_URL = "jdbc:trino://localhost:1";

  @Test
  void setsOnlyUserByDefault() {
    Properties actual = TrinoJdbcInputPlugin.buildProperties(taskOf(Map.of("user", "u")));

    assertEquals(properties(Map.of("user", "u")), actual);
  }

  @Test
  void setsPassword() {
    Properties actual =
        TrinoJdbcInputPlugin.buildProperties(taskOf(Map.of("user", "u", "password", "p")));

    assertEquals(properties(Map.of("user", "u", "password", "p")), actual);
  }

  @Test
  void setsSourceAndClientTags() {
    Properties actual =
        TrinoJdbcInputPlugin.buildProperties(
            taskOf(
                Map.of(
                    "user", "u",
                    "source", "embulk-job-123",
                    "client_tags", List.of("heavy", "daily"))));

    assertEquals(
        properties(Map.of("user", "u", "source", "embulk-job-123", "clientTags", "heavy,daily")),
        actual);
  }

  @Test
  void passesOptionsThrough() {
    Properties actual =
        TrinoJdbcInputPlugin.buildProperties(
            taskOf(Map.of("user", "u", "options", Map.of("SSL", "true"))));

    assertEquals(properties(Map.of("user", "u", "SSL", "true")), actual);
  }

  @Test
  void dedicatedKeysOverrideOptions() {
    Properties actual =
        TrinoJdbcInputPlugin.buildProperties(
            taskOf(
                Map.of(
                    "user",
                    "u",
                    "source",
                    "embulk-job-1",
                    "client_tags",
                    List.of("heavy"),
                    "options",
                    Map.of("user", "x", "source", "s", "clientTags", "t"))));

    assertEquals(
        properties(Map.of("user", "u", "source", "embulk-job-1", "clientTags", "heavy")), actual);
  }

  @Test
  void keepsOptionsWhenDedicatedKeysUnset() {
    Properties actual =
        TrinoJdbcInputPlugin.buildProperties(
            taskOf(Map.of("user", "u", "options", Map.of("source", "s", "clientTags", "t"))));

    assertEquals(properties(Map.of("user", "u", "source", "s", "clientTags", "t")), actual);
  }

  // The driver would split, trim, or drop these tags, or fail to send them in an HTTP header.
  @ParameterizedTest
  @NullSource
  @ValueSource(
      strings = {
        "a,b",
        "",
        " ",
        " a",
        "a ",
        "\ta",
        // No-break spaces and NEL, which String.strip() does not trim but the driver does.
        " ",
        " a",
        "a ",
        " a",
        "a ",
        "\u0085a",
        // Characters that an HTTP header cannot carry, even inside a tag.
        "a b",
        "重い",
        "a\tb",
        "a\u007fb"
      })
  void rejectsTagTheDriverWouldChange(String tag) {
    // Build the task outside assertThrows so that a config parsing error fails the test.
    TrinoJdbcPluginTask task = taskOf(Map.of("client_tags", Collections.singletonList(tag)));

    assertThrows(ConfigException.class, () -> TrinoJdbcInputPlugin.buildProperties(task));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", " ", " a", "a ", "a b", "日次"})
  void rejectsSourceThatCannotBeSent(String source) {
    TrinoJdbcPluginTask task = taskOf(Map.of("source", source));

    assertThrows(ConfigException.class, () -> TrinoJdbcInputPlugin.buildProperties(task));
  }

  // The driver trims only the ends of a tag.
  @Test
  void acceptsTagWithInnerSpace() {
    Properties actual =
        TrinoJdbcInputPlugin.buildProperties(
            taskOf(Map.of("user", "u", "client_tags", List.of("a b", "c d"))));

    assertEquals(properties(Map.of("user", "u", "clientTags", "a b,c d")), actual);
  }

  // Fails if a driver upgrade changes which characters the driver trims from tags. The driver uses
  // its shaded Guava, so refer to it only from tests.
  @Test
  void rejectsTagStartingWithEveryCharacterTheDriverTrims() {
    CharMatcher driverWhitespace = CharMatcher.whitespace();
    for (int c = Character.MIN_VALUE; c <= Character.MAX_VALUE; c++) {
      if (driverWhitespace.matches((char) c)) {
        TrinoJdbcPluginTask task = taskOf(Map.of("client_tags", List.of((char) c + "a")));
        assertThrows(
            ConfigException.class,
            () -> TrinoJdbcInputPlugin.buildProperties(task),
            String.format("U+%04X is not rejected", c));
      }
    }
  }

  // The plugin logs the properties only after the driver accepts them, so the value of an unknown
  // key must not reach the log through the error either.
  @Test
  void connectRejectsUnknownPropertyWithoutItsValue() {
    Properties props = properties(Map.of("user", "u", "access_token", "secret-value"));

    SQLException e =
        assertThrows(
            SQLException.class, () -> new TrinoJdbcInputPlugin().connect(UNREACHABLE_URL, props));

    assertTrue(e.getMessage().contains("access_token"), e.getMessage());
    assertFalse(e.getMessage().contains("secret-value"), e.getMessage());
  }

  // Logging after connecting relies on the driver checking the properties without contacting the
  // server.
  @Test
  void connectDoesNotContactServer() throws SQLException {
    Properties props = properties(Map.of("user", "u", "source", "s", "clientTags", "t"));

    try (Connection connection = new TrinoJdbcInputPlugin().connect(UNREACHABLE_URL, props)) {
      assertFalse(connection.isClosed());
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "password",
        "accessToken",
        "SSLKeyStorePassword",
        "SSLTrustStorePassword",
        "extraCredentials",
        "extraHeaders",
        // In case a driver accepts names in other cases.
        "AccessToken",
        // Names that say they are secrets.
        "clientSecret",
        "somePassword"
      })
  void masksSecret(String name) {
    Properties actual = TrinoJdbcInputPlugin.maskSecrets(properties(Map.of(name, "v")));

    assertEquals(properties(Map.of(name, "***")), actual);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "user",
        "source",
        "clientTags",
        "SSL",
        "sessionProperties",
        // Contain `token` or `credential`, but are not secrets.
        "traceToken",
        "externalAuthenticationTokenCache",
        "KerberosCredentialCachePath"
      })
  void showsNonSecret(String name) {
    Properties actual = TrinoJdbcInputPlugin.maskSecrets(properties(Map.of(name, "v")));

    assertEquals(properties(Map.of(name, "v")), actual);
  }

  @Test
  void maskSecretsDoesNotMutateInput() {
    Properties input = properties(Map.of("password", "p"));

    TrinoJdbcInputPlugin.maskSecrets(input);

    assertEquals(properties(Map.of("password", "p")), input);
  }

  private static Properties properties(Map<String, String> map) {
    Properties p = new Properties();
    p.putAll(map);
    return p;
  }
}
