package com.shotzok.visibility;

import java.io.IOException;
import java.util.List;
import org.bukkit.configuration.file.YamlConfiguration;

/** Independent of RTP availability; stored with the existing world-travel owner config. */
public record AntiEspConfig(boolean enabled, int revealDistance, int viewBelowY, int maximumViewDistance,
                            int refreshChunksPerTick, String bypassPermission, List<String> excludedWorlds) {
    // Off when the key is absent: an existing live rtp-portals.yml must opt in to a gameplay change.
    public static final AntiEspConfig DEFAULTS = new AntiEspConfig(false, 32, 15, 4, 4,
            "shotzokcore.antiesp.bypass", List.of());
    public AntiEspConfig { excludedWorlds = List.copyOf(excludedWorlds); }

    public static AntiEspConfig parse(YamlConfiguration yaml) throws IOException {
        Object enabled = yaml.get("anti-esp.enabled", DEFAULTS.enabled());
        Object permission = yaml.get("anti-esp.bypass-permission", DEFAULTS.bypassPermission());
        Object worlds = yaml.get("anti-esp.excluded-worlds", List.of());
        if (!(enabled instanceof Boolean) || !(permission instanceof String text) || text.isBlank()
                || !(worlds instanceof List<?> list) || list.stream().anyMatch(value -> !(value instanceof String))) {
            throw new IOException("Invalid anti-esp enabled, bypass-permission or excluded-worlds.");
        }
        return new AntiEspConfig((Boolean) enabled,
                integer(yaml, "reveal-distance-blocks", 32, 16, 96),
                integer(yaml, "view-distance-below-y", 15, -64, 320),
                integer(yaml, "maximum-view-distance-chunks", 4, 2, 4),
                integer(yaml, "refresh-chunks-per-tick", 4, 1, 32), text,
                list.stream().map(String.class::cast).toList());
    }

    private static int integer(YamlConfiguration yaml, String leaf, int fallback, int minimum, int maximum) throws IOException {
        Object value = yaml.get("anti-esp." + leaf, fallback);
        if (!(value instanceof Number number) || number.doubleValue() != number.intValue()
                || number.intValue() < minimum || number.intValue() > maximum) {
            throw new IOException("anti-esp." + leaf + " must be an integer from " + minimum + " to " + maximum);
        }
        return number.intValue();
    }
}
