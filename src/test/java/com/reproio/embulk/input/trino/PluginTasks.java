package com.reproio.embulk.input.trino;

import com.reproio.embulk.input.trino.TrinoJdbcInputPlugin.TrinoJdbcPluginTask;
import java.util.Map;
import org.embulk.config.ConfigSource;
import org.embulk.util.config.ConfigMapperFactory;
import org.embulk.util.config.modules.ZoneIdModule;

// Builds tasks from config the same way Embulk does, so tests go through the config parsing.
final class PluginTasks {
  // The same modules as AbstractJdbcInputPlugin uses.
  private static final ConfigMapperFactory CONFIG_MAPPER_FACTORY =
      ConfigMapperFactory.builder()
          .addDefaultModules()
          .addModule(ZoneIdModule.withLegacyNames())
          .build();

  private PluginTasks() {}

  static TrinoJdbcPluginTask taskOf(Map<String, Object> config) {
    ConfigSource source = CONFIG_MAPPER_FACTORY.newConfigSource();
    source.set("query", "SELECT 1");
    config.forEach(source::set);
    return CONFIG_MAPPER_FACTORY.createConfigMapper().map(source, TrinoJdbcPluginTask.class);
  }
}
