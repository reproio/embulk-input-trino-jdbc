package com.reproio.embulk.input.trino;

import io.trino.jdbc.TrinoDriver;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import org.embulk.config.ConfigException;
import org.embulk.input.jdbc.AbstractJdbcInputPlugin;
import org.embulk.input.jdbc.JdbcInputConnection;
import org.embulk.util.config.Config;
import org.embulk.util.config.ConfigDefault;

public class TrinoJdbcInputPlugin extends AbstractJdbcInputPlugin {

  @Override
  protected JdbcInputConnection newConnection(PluginTask task) throws SQLException {
    TrinoJdbcPluginTask t = (TrinoJdbcPluginTask) task;
    DriverManager.registerDriver(new TrinoDriver());
    Properties properties =
        buildProperties(
            t.getOptions().toProperties(),
            t.getUser(),
            t.getPassword(),
            t.getSource(),
            t.getClientTags());
    String url = buildUrl(t);
    Connection connection = DriverManager.getConnection(url, properties);
    return new TrinoJdbcInputConnection(connection);
  }

  // Dedicated config keys override the same properties given in `options`.
  static Properties buildProperties(
      Properties options,
      String user,
      Optional<String> password,
      Optional<String> source,
      List<String> clientTags) {
    Properties properties = new Properties();
    properties.putAll(options);
    properties.setProperty("user", user);
    password.ifPresent(p -> properties.setProperty("password", p));
    source.ifPresent(s -> properties.setProperty("source", s));
    if (!clientTags.isEmpty()) {
      for (String tag : clientTags) {
        // The driver splits clientTags on commas, so a comma would split one tag into two.
        if (tag.contains(",")) {
          throw new ConfigException("client_tags must not contain ',': " + tag);
        }
      }
      properties.setProperty("clientTags", String.join(",", clientTags));
    }
    return properties;
  }

  // Build URL such as `jdbc:trino://${host}:${port}/${catalog}/${schema}`
  private String buildUrl(TrinoJdbcPluginTask t) {
    var b = new StringBuilder("jdbc:trino://");
    b.append(t.getHost());
    b.append(":");
    b.append(t.getPort());
    if (t.getCatalog().isPresent()) {
      b.append("/");
      b.append(t.getCatalog().get());
      if (t.getSchema().isPresent()) {
        b.append("/");
        b.append(t.getSchema().get());
      }
    }
    return b.toString();
  }

  @Override
  protected Class<? extends PluginTask> getTaskClass() {
    return TrinoJdbcPluginTask.class;
  }

  // See https://trino.io/docs/current/client/jdbc.html
  interface TrinoJdbcPluginTask extends PluginTask {

    @Config("driver_path")
    @ConfigDefault("null")
    Optional<String> getDriverPath();

    @Config("host")
    @ConfigDefault("\"localhost\"")
    String getHost();

    @Config("port")
    @ConfigDefault("8080")
    int getPort();

    @Config("user")
    @ConfigDefault("\"embulk\"")
    String getUser();

    @Config("password")
    @ConfigDefault("null")
    Optional<String> getPassword();

    @Config("catalog")
    @ConfigDefault("null")
    Optional<String> getCatalog();

    @Config("schema")
    @ConfigDefault("null")
    Optional<String> getSchema();

    // Resource group selectors can match on the source with `sourceRegex`.
    @Config("source")
    @ConfigDefault("null")
    Optional<String> getSource();

    // Resource group selectors can match on the client tags with `clientTags`.
    @Config("client_tags")
    @ConfigDefault("[]")
    List<String> getClientTags();
  }
}
