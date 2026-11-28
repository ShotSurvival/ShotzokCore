package com.shotzok.core;

import com.shotzok.core.text.ConfigText;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Renders the owner-configured console banner after authoritative startup has
 * completed. Existing files are loaded as-is so removed owner lines are never
 * restored by a defaults merge.
 */
final class StartupBanner {
    static final String RESOURCE_NAME = "startup-banner.yml";

    private final ShotzokCorePlugin plugin;
    private final boolean enabled;
    private final List<String> lines;
    private final AtomicBoolean shown = new AtomicBoolean();

    private StartupBanner(
            ShotzokCorePlugin plugin,
            boolean enabled,
            List<String> lines
    ) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.enabled = enabled;
        this.lines = List.copyOf(Objects.requireNonNull(lines, "lines"));
    }

    static StartupBanner load(ShotzokCorePlugin plugin) {
        Objects.requireNonNull(plugin, "plugin");
        try {
            OwnerConfigLoader loader = new OwnerConfigLoader(
                    plugin,
                    OwnerConfigProfile.STARTUP_BANNER);
            YamlConfiguration yaml = loader.loadInitialValidated(
                    CommunicationConfigValidation::startupBanner);
            return new StartupBanner(
                    plugin,
                    yaml.getBoolean("enabled", true),
                    decodeLines(yaml));
        } catch (IOException | RuntimeException exception) {
            plugin.getLogger().warning(
                    "Could not load " + RESOURCE_NAME + "; the startup banner "
                            + "will remain hidden: " + safeMessage(exception));
            return new StartupBanner(plugin, false, List.of());
        }
    }

    void show(long elapsedMillis) {
        if (!enabled || lines.isEmpty() || !shown.compareAndSet(false, true)) {
            return;
        }
        Map<String, String> placeholders = Map.of(
                "version", plugin.getPluginMeta().getVersion(),
                "boot_ms", Long.toString(Math.max(0L, elapsedMillis)));
        for (String line : lines) {
            plugin.getServer().getConsoleSender().sendMessage(
                    ConfigText.parse(line, placeholders));
        }
    }

    boolean enabled() {
        return enabled;
    }

    List<String> lines() {
        return lines;
    }

    static List<String> decodeLines(YamlConfiguration yaml) throws IOException {
        if (!yaml.contains("lines")) {
            return List.of();
        }
        Object raw = yaml.get("lines");
        if (raw instanceof String block) {
            return List.of(block.split("\\n", -1));
        }
        if (raw instanceof List<?> list) {
            List<String> lines = new ArrayList<>(list.size());
            for (Object value : list) {
                if (!(value instanceof String line)) {
                    throw new IOException(
                            "Startup banner list entries must be text.");
                }
                lines.add(line);
            }
            return List.copyOf(lines);
        }
        throw new IOException("Startup banner lines must be a block or text list.");
    }

    private static String safeMessage(Exception exception) {
        String message = exception.getMessage();
        if (message == null || message.isBlank()) {
            return exception.getClass().getSimpleName();
        }
        return message.replaceAll("[\\r\\n\\t]", " ");
    }
}
