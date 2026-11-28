package com.shotzok.core;

import java.util.Objects;
import org.bukkit.configuration.file.YamlConfiguration;

record RtpLoadedConfig(
        RtpConfigurationSnapshot snapshot,
        YamlConfiguration yaml
) {
    RtpLoadedConfig {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(yaml, "yaml");
    }
}
