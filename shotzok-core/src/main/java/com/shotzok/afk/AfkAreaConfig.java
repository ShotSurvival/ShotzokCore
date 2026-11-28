package com.shotzok.afk;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

final class AfkAreaConfig {
    private AfkAreaConfig() {
    }

    static List<AfkArea> load(YamlConfiguration config) {
        ConfigurationSection section = config.getConfigurationSection("areas");
        if (section == null) {
            return List.of();
        }
        List<AfkArea> areas = new ArrayList<>();
        for (String id : section.getKeys(false)) {
            String path = "areas." + id;
            if (!config.getBoolean(path + ".enabled", true) || !complete(config, path)) {
                continue;
            }
            String world = config.getString(path + ".world", "");
            if (world.isBlank()) {
                continue;
            }
            areas.add(new AfkArea(
                    id,
                    world,
                    config.getInt(path + ".min.x"),
                    config.getInt(path + ".min.y"),
                    config.getInt(path + ".min.z"),
                    config.getInt(path + ".max.x"),
                    config.getInt(path + ".max.y"),
                    config.getInt(path + ".max.z")));
        }
        areas.sort(Comparator.comparing(AfkArea::id, String.CASE_INSENSITIVE_ORDER));
        return List.copyOf(areas);
    }

    static void write(YamlConfiguration config, AfkArea area) {
        String path = "areas." + area.id();
        config.set(path + ".enabled", true);
        config.set(path + ".world", area.world());
        config.set(path + ".min.x", area.minX());
        config.set(path + ".min.y", area.minY());
        config.set(path + ".min.z", area.minZ());
        config.set(path + ".max.x", area.maxX());
        config.set(path + ".max.y", area.maxY());
        config.set(path + ".max.z", area.maxZ());
    }

    private static boolean complete(YamlConfiguration config, String path) {
        return config.contains(path + ".min.x")
                && config.contains(path + ".min.y")
                && config.contains(path + ".min.z")
                && config.contains(path + ".max.x")
                && config.contains(path + ".max.y")
                && config.contains(path + ".max.z");
    }
}
