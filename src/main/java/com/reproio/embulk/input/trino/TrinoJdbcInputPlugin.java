package com.reproio.embulk.input.trino;

import io.trino.jdbc.TrinoDriver;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.embulk.config.ConfigException;
import org.embulk.input.jdbc.AbstractJdbcInputPlugin;
import org.embulk.input.jdbc.JdbcInputConnection;
import org.embulk.util.config.Config;
import org.embulk.util.config.ConfigDefault;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class TrinoJdbcInputPlugin extends AbstractJdbcInputPlugin {
  private static final Logger logger = LoggerFactory.getLogger(TrinoJdbcInputPlugin.class);

  // Connection properties of the driver whose values are secrets. Matching by name instead of
  // keeping only known safe properties keeps the other settings visible for debugging. A generic
  // pattern such as `token` would also hide non-secrets such as traceToken.
  // Compare case-insensitively: the log is written before the driver rejects a misspelled key.
  private static final Set<String> SECRET_PROPERTY_NAMES =
      new TreeSet<>(String.CASE_INSENSITIVE_ORDER);

  static {
    SECRET_PROPERTY_NAMES.addAll(
        List.of(
            "password",
            "accessToken",
            "SSLKeyStorePassword",
            "SSLTrustStorePassword",
            "extraCredentials",
            // Not in trino-jdbc 442, but newer drivers accept it.
            "extraHeaders"));
  }

  // Also masks secrets that future drivers may add, if their names say so.
  private static final Pattern SECRET_PROPERTY_NAME_PATTERN =
      Pattern.compile("password|secret", Pattern.CASE_INSENSITIVE);

  @Override
  protected JdbcInputConnection newConnection(PluginTask task) throws SQLException {
    TrinoJdbcPluginTask t = (TrinoJdbcPluginTask) task;
    DriverManager.registerDriver(new TrinoDriver());
    Properties properties = buildProperties(t);
    String url = buildUrl(t);
    logConnectionProperties(url, properties);
    Connection connection = DriverManager.getConnection(url, properties);
    return new TrinoJdbcInputConnection(connection);
  }

  // The base class masks only `password`, but `options` can carry other secrets.
  @Override
  protected void logConnectionProperties(String url, Properties properties) {
    logger.info("Connecting to {} properties {}", url, maskSecrets(properties));
  }

  // Dedicated config keys override the same properties given in `options`.
  static Properties buildProperties(TrinoJdbcPluginTask task) {
    validateClientTags(task.getClientTags());

    Properties properties = task.getOptions().toProperties();
    properties.setProperty("user", task.getUser());
    task.getPassword().ifPresent(p -> properties.setProperty("password", p));
    task.getSource().ifPresent(s -> properties.setProperty("source", s));
    if (!task.getClientTags().isEmpty()) {
      properties.setProperty("clientTags", String.join(",", task.getClientTags()));
    }
    return properties;
  }

  // The driver splits clientTags on commas, trims each tag, and drops empty ones. Reject tags that
  // the driver would split, change, or drop.
  private static void validateClientTags(List<String> tags) {
    for (String tag : tags) {
      if (tag == null || tag.codePoints().allMatch(TrinoJdbcInputPlugin::isTrimmedByDriver)) {
        throw new ConfigException("client_tags must not contain an empty tag");
      }
      if (tag.contains(",")) {
        throw new ConfigException("client_tags must not contain ',': " + tag);
      }
      if (isTrimmedByDriver(tag.codePointAt(0))
          || isTrimmedByDriver(tag.codePointBefore(tag.length()))) {
        throw new ConfigException(
            "client_tags must not start or end with whitespace: '" + tag + "'");
      }
    }
  }

  // The driver trims with Guava's CharMatcher.whitespace(), which also matches no-break spaces
  // such as U+00A0 and NEL (U+0085). String.strip() does not trim them, so check them here.
  static boolean isTrimmedByDriver(int codePoint) {
    return Character.isWhitespace(codePoint)
        || Character.isSpaceChar(codePoint)
        || codePoint == 0x0085;
  }

  // Returns a copy for logging, with every property whose name looks like a secret masked.
  static Properties maskSecrets(Properties properties) {
    Properties masked = new Properties();
    for (String name : properties.stringPropertyNames()) {
      if (isSecret(name)) {
        masked.setProperty(name, "***");
      } else {
        masked.setProperty(name, properties.getProperty(name));
      }
    }
    return masked;
  }

  private static boolean isSecret(String propertyName) {
    return SECRET_PROPERTY_NAMES.contains(propertyName)
        || SECRET_PROPERTY_NAME_PATTERN.matcher(propertyName).find();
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

    // Resource group selectors can match on the source with `source`.
    @Config("source")
    @ConfigDefault("null")
    Optional<String> getSource();

    // Resource group selectors can match on the client tags with `clientTags`.
    @Config("client_tags")
    @ConfigDefault("[]")
    List<String> getClientTags();
  }
}
