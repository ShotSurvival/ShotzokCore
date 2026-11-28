package com.shotzok.advancementxp;

import com.shotzok.core.gui.GuiConfigValidation;
import com.shotzok.core.sound.ConfiguredSoundAdapter;
import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/** Strict semantic publication checks for leaderboards.yml. */
public final class LeaderboardConfigValidation {
    private static final Set<String> TYPES = Set.of(
            "ADVANCEMENT_LEVEL",
            "EXCELLENT_ECONOMY",
            "VANILLA_STATISTIC",
            "SHOTZOK_MONEY");

    private LeaderboardConfigValidation() {
    }

    public static YamlConfiguration validate(YamlConfiguration candidate)
            throws IOException {
        validateMenu(candidate);
        validateTop(candidate);
        return candidate;
    }

    private static void validateMenu(YamlConfiguration candidate)
            throws IOException {
        if (!candidate.contains("leaderboards-menu")) {
            return;
        }
        int size = candidate.contains("leaderboards-menu.size")
                ? GuiConfigValidation.inventorySize(
                candidate, "leaderboards-menu.size")
                : 27;
        for (String path : List.of(
                "leaderboards-menu.open-slot",
                "leaderboards-menu.level-slot",
                "leaderboards-menu.back-slot")) {
            if (candidate.contains(path)) {
                GuiConfigValidation.slot(candidate, path, size);
            }
        }
        if (candidate.contains("leaderboards-menu.entry-slots")) {
            GuiConfigValidation.slots(
                    candidate, "leaderboards-menu.entry-slots", size);
        }
        for (String path : List.of(
                "leaderboards-menu.open-item",
                "leaderboards-menu.level-item",
                "leaderboards-menu.back-item",
                "leaderboards-menu.money-unavailable-item",
                "leaderboards-menu.filler")) {
            validateItem(candidate, path);
        }
        positiveInt(candidate, "leaderboards-menu.dialog.columns");
        positiveInt(candidate, "leaderboards-menu.dialog.button-width");
        positiveInt(candidate, "leaderboards-menu.max-entries");

        ConfigurationSection entries = candidate.getConfigurationSection(
                "leaderboards-menu.entries");
        if (entries == null) {
            return;
        }
        Set<Integer> occupied = new LinkedHashSet<>();
        for (String id : entries.getKeys(false)) {
            String path = "leaderboards-menu.entries." + id;
            if (!candidate.isString(path + ".type")) {
                throw new IOException("Leaderboard type must be text: " + id);
            }
            String type = candidate.getString(path + ".type", "")
                    .toUpperCase(java.util.Locale.ROOT);
            if (!TYPES.contains(type)) {
                throw new IOException("Unknown leaderboard type: " + type);
            }
            if (type.equals("EXCELLENT_ECONOMY")
                    && (!candidate.isString(path + ".currency")
                    || candidate.getString(path + ".currency", "").isBlank())) {
                throw new IOException(
                        "ExcellentEconomy leaderboard currency is required: "
                                + id);
            }
            if (type.equals("VANILLA_STATISTIC")
                    && (!candidate.isString(path + ".statistic")
                    || candidate.getString(path + ".statistic", "").isBlank())) {
                throw new IOException(
                        "Vanilla leaderboard statistic is required: " + id);
            }
            GuiConfigValidation.slot(candidate, path + ".slot", size);
            GuiConfigValidation.material(candidate, path + ".material");
            if (!candidate.isString(path + ".name")) {
                throw new IOException("Leaderboard name must be text: " + id);
            }
            legacyLore(candidate, path + ".lore");
            if (candidate.getBoolean(path + ".enabled", true)
                    && !occupied.add(candidate.getInt(path + ".slot"))) {
                throw new IOException(
                        "Enabled leaderboard entries cannot share a slot.");
            }
        }
    }

    private static void validateTop(YamlConfiguration candidate)
            throws IOException {
        if (!candidate.contains("top-gui")) {
            return;
        }
        int size = candidate.contains("top-gui.size")
                ? GuiConfigValidation.inventorySize(candidate, "top-gui.size")
                : 54;
        for (String path : List.of(
                "top-gui.previous-slot",
                "top-gui.own-slot",
                "top-gui.next-slot")) {
            if (candidate.contains(path)) {
                GuiConfigValidation.slot(candidate, path, size);
            }
        }
        if (candidate.contains("top-gui.slots")) {
            GuiConfigValidation.slots(candidate, "top-gui.slots", size);
        }
        for (String path : List.of(
                "top-gui.filler",
                "top-gui.generic-player-item",
                "top-gui.generic-own-item",
                "top-gui.previous-item",
                "top-gui.next-item")) {
            validateItem(candidate, path);
        }
        if (candidate.contains("top-gui.sounds.page-change")) {
            ConfiguredSoundAdapter.read(
                    candidate, "top-gui.sounds.page-change");
        }
    }

    private static void validateItem(
            YamlConfiguration candidate,
            String path
    ) throws IOException {
        if (!candidate.contains(path)) {
            return;
        }
        if (candidate.contains(path + ".material")) {
            GuiConfigValidation.material(candidate, path + ".material");
        }
        if (candidate.contains(path + ".name")
                && !candidate.isString(path + ".name")) {
            throw new IOException("Leaderboard item name must be text: " + path);
        }
        if (candidate.contains(path + ".lore")) {
            legacyLore(candidate, path + ".lore");
        }
    }

    private static void legacyLore(
            YamlConfiguration candidate,
            String path
    ) throws IOException {
        Object raw = candidate.get(path);
        if (!(raw instanceof List<?> values)) {
            throw new IOException("Leaderboard lore must be a list: " + path);
        }
        for (Object value : values) {
            if (value == null || value instanceof String) {
                continue;
            }
            if (value instanceof List<?> nested && nested.isEmpty()) {
                continue;
            }
            throw new IOException(
                    "Leaderboard lore contains an unsupported value: " + path);
        }
    }

    private static void positiveInt(
            YamlConfiguration candidate,
            String path
    ) throws IOException {
        if (!candidate.contains(path)) {
            return;
        }
        if (!candidate.isInt(path) || candidate.getInt(path) <= 0) {
            throw new IOException("Expected a positive integer: " + path);
        }
    }
}
