package com.shotzok.core.message;

import java.io.IOException;
import java.util.Locale;
import java.util.Objects;
import org.bukkit.configuration.ConfigurationSection;

/** Backward-compatible, read-only decoder for configured messages. */
public final class ConfiguredMessageAdapter {
    private ConfiguredMessageAdapter() {
    }

    public static ConfiguredMessage read(
            ConfigurationSection config,
            String path,
            MessageDelivery legacyDelivery
    ) throws IOException {
        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(legacyDelivery, "legacyDelivery");
        if (config.isString(path)) {
            return new ConfiguredMessage(config.getString(path, ""), legacyDelivery);
        }
        if (!config.isConfigurationSection(path)) {
            throw new IOException(
                    "Configured message must be text or a text/delivery mapping: "
                            + path);
        }
        if (!config.isString(path + ".text")) {
            throw new IOException("Configured message text must be a string: " + path);
        }
        String text = config.getString(path + ".text", "");
        Object configuredDelivery = config.get(path + ".delivery");
        if (configuredDelivery == null) {
            return new ConfiguredMessage(text, legacyDelivery);
        }
        if (!(configuredDelivery instanceof String raw) || raw.isBlank()) {
            throw new IOException("Configured message delivery must be text: " + path);
        }
        try {
            return new ConfiguredMessage(
                    text,
                    MessageDelivery.valueOf(raw.trim().toUpperCase(Locale.ROOT)));
        } catch (IllegalArgumentException exception) {
            throw new IOException(
                    "Unknown configured message delivery at " + path
                            + ": expected CHAT, ACTION_BAR, or DISABLED.",
                    exception);
        }
    }
}
