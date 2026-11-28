package com.shotzok.events;

import java.util.List;
import org.bukkit.configuration.file.YamlConfiguration;

final class EventConfigPolicy {
    private static final int CURRENT_CONFIG_VERSION = 4;
    private static final String STAGE_COMPLETE_PATH =
            "messages.broadcast-tournament-stage-complete";
    private static final String VERSION_ONE_STAGE_COMPLETE =
            "&6Tournament stage &f%completed_stage% &6finished. Stage "
                    + "&f%stage%&6, %event%, is ready for staff to start.";
    private static final String VERSION_TWO_USAGE =
            "&cUsage: /event [leave|status] or /event admin";
    private static final List<String> SPECTATOR_MESSAGE_PATHS = List.of(
            "messages.spectating",
            "messages.spectate-left",
            "messages.spectate-failed",
            "messages.spectate-participant-denied",
            "messages.spectate-leave-first",
            "messages.spectate-teleport-blocked",
            "messages.spectate-gamemode-locked");
    private static final List<String> FINAL_SERIES_MESSAGE_PATHS = List.of(
            "messages.broadcast-tournament-final-point",
            "messages.broadcast-tournament-final-rematch",
            "messages.broadcast-tournament-final-rematch-paused");
    private static final List<String> TOURNAMENT_PREFIXES = List.of(
            "messages.no-active-tournament",
            "messages.tournament-",
            "messages.broadcast-tournament-",
            "menus.admin.tournament",
            "menus.tournament-builder",
            "menus.tournament-presets",
            "menus.tournament-control",
            "menus.cancel-tournament");

    private EventConfigPolicy() {
    }

    static void migrate(
            YamlConfiguration current,
            YamlConfiguration defaults
    ) {
        if (current.contains("config-version")
                && !current.isInt("config-version")) {
            return;
        }
        int version = current.getInt("config-version", 0);
        if (version >= CURRENT_CONFIG_VERSION) {
            return;
        }
        if (version < 1) {
            for (String path : defaults.getKeys(true)) {
                if (!defaults.isConfigurationSection(path)
                        && TOURNAMENT_PREFIXES.stream().anyMatch(path::startsWith)
                        && !current.contains(path)) {
                    current.set(path, defaults.get(path));
                }
            }
        }
        if (version < 2 && VERSION_ONE_STAGE_COMPLETE.equals(
                current.getString(STAGE_COMPLETE_PATH))) {
            current.set(STAGE_COMPLETE_PATH,
                    defaults.get(STAGE_COMPLETE_PATH));
        }
        if (version < 3) {
            for (String path : SPECTATOR_MESSAGE_PATHS) {
                if (!current.contains(path)) {
                    current.set(path, defaults.get(path));
                }
            }
            if (VERSION_TWO_USAGE.equals(current.getString("messages.usage"))) {
                current.set("messages.usage", defaults.get("messages.usage"));
            }
        }
        if (version < 4) {
            if (current.isConfigurationSection("menus.tournament-builder")) {
                copyMissingLeaves(
                        current,
                        defaults,
                        "menus.tournament-builder.first-to");
            }
            if (current.isConfigurationSection("messages")) {
                for (String path : FINAL_SERIES_MESSAGE_PATHS) {
                    if (!current.contains(path)) {
                        current.set(path, defaults.get(path));
                    }
                }
            }
        }
        current.set("config-version", CURRENT_CONFIG_VERSION);
    }

    private static void copyMissingLeaves(
            YamlConfiguration current,
            YamlConfiguration defaults,
            String root
    ) {
        for (String path : defaults.getKeys(true)) {
            if (path.startsWith(root + ".")
                    && !defaults.isConfigurationSection(path)
                    && !current.contains(path)) {
                current.set(path, defaults.get(path));
            }
        }
    }
}
