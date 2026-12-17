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
  // Compare case-insensitively in case a driver accepts names in other cases.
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
    return new TrinoJdbcInputConnection(connect(url, properties));
  }

  // Logs the properties only after the driver accepts them. A key the driver does not know, such
  // as `access_token`, may carry a secret that maskSecrets does not recognize, and the driver
  // rejects such keys without contacting the server. On failure, log only the property names.
  Connection connect(String url, Properties properties) throws SQLException {
    Connection connection;
    try {
      connection = DriverManager.getConnection(url, properties);
    } catch (SQLException e) {
      logger.error(
          "Failed to connect to {} with properties {}",
          url,
          new TreeSet<>(properties.stringPropertyNames()));
      throw e;
    }
    logConnectionProperties(url, properties);
    return connection;
  }

  // The base class masks only `password`, but `options` can carry other secrets.
  @Override
  protected void logConnectionProperties(String url, Properties properties) {
    logger.info("Connecting to {} properties {}", url, maskSecrets(properties));
  }

  // Dedicated config keys override the same properties given in `options`.
  static Properties buildProperties(TrinoJdbcPluginTask task) {
    task.getSource().ifPresent(s -> validateHeaderValue("source", s));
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
      if (tag == null || tag.isEmpty()) {
        throw new ConfigException("client_tags must not contain an empty tag");
      }
      validateHeaderValue("client_tags", tag);
      if (tag.contains(",")) {
        throw new ConfigException("client_tags must not contain ',': " + tag);
      }
    }
  }

  // The driver sends source and client tags in HTTP headers. OkHttp, which the driver uses,
  // rejects characters other than printable ASCII when it sends the query, and trims the spaces at
  // both ends of a header value. Within printable ASCII, the space is also the only character that
  // the driver trims from a tag. Reject these values here so that the job fails before it starts.
  private static void validateHeaderValue(String key, String value) {
    if (value.isEmpty()) {
      throw new ConfigException(key + " must not be empty");
    }
    if (!value.chars().allMatch(c -> c >= 0x20 && c <= 0x7e)) {
      throw new ConfigException(
          key + " must contain only printable ASCII characters: '" + value + "'");
    }
    if (value.startsWith(" ") || value.endsWith(" ")) {
      throw new ConfigException(key + " must not start or end with a space: '" + value + "'");
    }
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
