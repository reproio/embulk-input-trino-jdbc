package com.reproio.embulk.input.trino;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import org.embulk.config.ConfigException;
import org.junit.jupiter.api.Test;

class TrinoJdbcInputPluginTest {

  @Test
  void setsUserAndPasswordOnly() {
    Properties actual =
        TrinoJdbcInputPlugin.buildProperties(
            new Properties(), "u", Optional.empty(), Optional.empty(), List.of());

    assertEquals(properties(Map.of("user", "u")), actual);
  }

  @Test
  void setsPassword() {
    Properties actual =
        TrinoJdbcInputPlugin.buildProperties(
            new Properties(), "u", Optional.of("p"), Optional.empty(), List.of());

    assertEquals(properties(Map.of("user", "u", "password", "p")), actual);
  }

  @Test
  void setsSourceAndClientTags() {
    Properties actual =
        TrinoJdbcInputPlugin.buildProperties(
            new Properties(),
            "u",
            Optional.empty(),
            Optional.of("embulk-job-123"),
            List.of("heavy", "daily"));

    assertEquals(
        properties(Map.of("user", "u", "source", "embulk-job-123", "clientTags", "heavy,daily")),
        actual);
  }

  @Test
  void passesOptionsThrough() {
    Properties actual =
        TrinoJdbcInputPlugin.buildProperties(
            properties(Map.of("SSL", "true")), "u", Optional.empty(), Optional.empty(), List.of());

    assertEquals(properties(Map.of("user", "u", "SSL", "true")), actual);
  }

  @Test
  void dedicatedKeysOverrideOptions() {
    Properties actual =
        TrinoJdbcInputPlugin.buildProperties(
            properties(Map.of("user", "x", "source", "s", "clientTags", "t")),
            "u",
            Optional.empty(),
            Optional.of("embulk-job-1"),
            List.of("heavy"));

    assertEquals(
        properties(Map.of("user", "u", "source", "embulk-job-1", "clientTags", "heavy")), actual);
  }

  @Test
  void keepsOptionsWhenDedicatedKeysUnset() {
    Properties actual =
        TrinoJdbcInputPlugin.buildProperties(
            properties(Map.of("source", "s", "clientTags", "t")),
            "u",
            Optional.empty(),
            Optional.empty(),
            List.of());

    assertEquals(properties(Map.of("user", "u", "source", "s", "clientTags", "t")), actual);
  }

  @Test
  void rejectsTagWithComma() {
    assertThrows(
        ConfigException.class,
        () ->
            TrinoJdbcInputPlugin.buildProperties(
                new Properties(), "u", Optional.empty(), Optional.empty(), List.of("a,b")));
  }

  @Test
  void doesNotMutateOptions() {
    Properties options = properties(Map.of("SSL", "true"));

    TrinoJdbcInputPlugin.buildProperties(
        options, "u", Optional.of("p"), Optional.of("s"), List.of("heavy"));

    assertEquals(properties(Map.of("SSL", "true")), options);
  }

  @Test
  void masksSecretsForLogging() {
    Properties actual =
        TrinoJdbcInputPlugin.maskSecrets(
            properties(
                Map.of(
                    "user", "u",
                    "password", "p",
                    "accessToken", "t",
                    "SSLKeyStorePassword", "k",
                    "clientSecret", "c",
                    "source", "embulk-job-1",
                    "clientTags", "heavy")));

    assertEquals(
        properties(
            Map.of(
                "user", "u",
                "password", "***",
                "accessToken", "***",
                "SSLKeyStorePassword", "***",
                "clientSecret", "***",
                "source", "embulk-job-1",
                "clientTags", "heavy")),
        actual);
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
