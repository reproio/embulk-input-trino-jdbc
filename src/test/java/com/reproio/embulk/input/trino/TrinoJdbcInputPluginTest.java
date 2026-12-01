package com.reproio.embulk.input.trino;

import static com.reproio.embulk.input.trino.PluginTasks.taskOf;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.reproio.embulk.input.trino.TrinoJdbcInputPlugin.TrinoJdbcPluginTask;
import io.trino.jdbc.$internal.guava.base.CharMatcher;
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

  // The driver would split, trim, or drop these tags.
  @ParameterizedTest
  @NullSource
  @ValueSource(
      strings = {
        "a,b",
        "",
        " ",
        " a",
        "a ",
        // No-break spaces and NEL, which String.strip() does not trim but the driver does.
        " ",
        " a",
        "a ",
        " a",
        "a ",
        "\u0085a"
      })
  void rejectsTagTheDriverWouldChange(String tag) {
    // Build the task outside assertThrows so that a config parsing error fails the test.
    TrinoJdbcPluginTask task = taskOf(Map.of("client_tags", Collections.singletonList(tag)));

    assertThrows(ConfigException.class, () -> TrinoJdbcInputPlugin.buildProperties(task));
  }

  // The driver trims only the ends of a tag.
  @Test
  void acceptsTagWithInnerWhitespace() {
    Properties actual =
        TrinoJdbcInputPlugin.buildProperties(
            taskOf(Map.of("user", "u", "client_tags", List.of("a b", "c d"))));

    assertEquals(properties(Map.of("user", "u", "clientTags", "a b,c d")), actual);
  }

  // Fails if a driver upgrade changes which characters the driver trims from tags. The driver uses
  // its shaded Guava, so refer to it only from tests.
  @Test
  void checksEveryCharacterTheDriverTrims() {
    CharMatcher driverWhitespace = CharMatcher.whitespace();
    for (int c = Character.MIN_VALUE; c <= Character.MAX_VALUE; c++) {
      if (driverWhitespace.matches((char) c)) {
        assertTrue(
            TrinoJdbcInputPlugin.isTrimmedByDriver(c), String.format("U+%04X is not checked", c));
      }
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
        // The log is written before the driver rejects a misspelled key.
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
