package com.shotzok.core;

import com.shotzok.core.gui.GuiConfigValidation;
import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/** Typed publication checks for the Phase C4 owner-facing GUI surfaces. */
public final class PlayerInterfaceConfigValidation {
    private PlayerInterfaceConfigValidation() {
    }

    public static YamlConfiguration profile(YamlConfiguration candidate)
            throws IOException {
        int size = optionalSize(candidate, "gui.size", 27);
        validateNamedSlots(candidate, "gui.slots", size, true);
        validateItems(candidate, "gui.items");
        messages(candidate);
        if (candidate.contains("luckperms.cosmetic-priority")
                && (!candidate.isInt("luckperms.cosmetic-priority")
                || candidate.getInt("luckperms.cosmetic-priority") < 0)) {
            throw new IOException(
                    "LuckPerms cosmetic priority must be a non-negative integer.");
        }
        return candidate;
    }

    public static YamlConfiguration ranks(YamlConfiguration candidate)
            throws IOException {
        validateEntryMenu(candidate, "menu", "ranks");
        validateEntryMenu(candidate, "creator-menu", "items");
        validateCheckRank(candidate);
        messages(candidate);
        return candidate;
    }

    private static void validateCheckRank(YamlConfiguration candidate)
            throws IOException {
        if (!candidate.contains("check-rank")) {
            return;
        }
        String permission = candidate.getString("check-rank.permission");
        if (permission == null || permission.isBlank()) {
            throw new IOException(
                    "check-rank.permission must be non-blank text.");
        }
        textList(candidate, "check-rank.ignored-groups");
        ConfigurationSection names = candidate.getConfigurationSection(
                "check-rank.display-names");
        if (names != null) {
            for (String group : names.getKeys(false)) {
                String path = "check-rank.display-names." + group;
                if (!candidate.isString(path)
                        || candidate.getString(path, "").isBlank()) {
                    throw new IOException(
                            "Rank display names must be non-blank text: " + path);
                }
            }
        }
        String maximum = "check-rank.time-format.maximum-parts";
        if (!candidate.isInt(maximum)
                || candidate.getInt(maximum) < 1
                || candidate.getInt(maximum) > 4) {
            throw new IOException(
                    "Rank time maximum-parts must be between 1 and 4.");
        }
        String separator = candidate.getString(
                "check-rank.time-format.separator");
        if (separator == null || separator.length() > 16) {
            throw new IOException(
                    "Rank time separator must be text of at most 16 characters.");
        }
        for (String unit : List.of("days", "hours", "minutes", "seconds")) {
            String path = "check-rank.time-format." + unit;
            String template = candidate.getString(path);
            if (template == null || template.length() > 64
                    || !template.contains("%value%")) {
                throw new IOException(
                        "Rank time unit must contain %value%: " + path);
            }
        }
    }

    public static YamlConfiguration guide(YamlConfiguration candidate)
            throws IOException {
        int size = optionalSize(candidate, "menu.size", 27);
        validateEntries(candidate, "menu.buttons", size);
        validateOptionalItem(candidate, "menu.close", size);
        validateOptionalItem(candidate, "menu.filler", size);
        if (candidate.contains("first-join.delay-ticks")) {
            boundedLong(candidate, "first-join.delay-ticks", 0L,
                    Long.MAX_VALUE);
        }
        if (candidate.contains("first-join.duration-seconds")) {
            boundedLong(candidate, "first-join.duration-seconds", 1L, 3_600L);
        }
        if (candidate.contains("first-join.repeat-interval-ticks")) {
            boundedLong(candidate, "first-join.repeat-interval-ticks", 1L,
                    Long.MAX_VALUE);
        }
        messages(candidate);
        return candidate;
    }

    public static YamlConfiguration rules(YamlConfiguration candidate)
            throws IOException {
        int size = optionalSize(candidate, "gui.size", 27);
        for (String path : List.of(
                "gui.previous-slot", "gui.next-slot", "gui.back-slot")) {
            if (candidate.contains(path)) {
                GuiConfigValidation.slot(candidate, path, size);
            }
        }
        for (String path : List.of("gui.rule-slots", "gui.category-slots")) {
            if (candidate.contains(path)) {
                GuiConfigValidation.slots(candidate, path, size);
            }
        }
        for (String path : List.of(
                "gui.rule-item", "gui.previous-item", "gui.next-item",
                "gui.back-item")) {
            if (candidate.contains(path)) {
                GuiConfigValidation.item(candidate, path);
            }
        }
        if (candidate.contains("gui.wrap-width")
                && (!candidate.isInt("gui.wrap-width")
                || candidate.getInt("gui.wrap-width") < 12)) {
            throw new IOException("Rules wrap width must be at least 12.");
        }
        textList(candidate, "rules");
        Object rawCategories = candidate.get("categories");
        if (rawCategories != null) {
            if (!(rawCategories instanceof List<?> categories)) {
                throw new IOException("Rules categories must be a list.");
            }
            for (Object rawCategory : categories) {
                if (!(rawCategory instanceof Map<?, ?> category)) {
                    throw new IOException("Every Rules category must be a map.");
                }
                for (String field : List.of("id", "name", "material")) {
                    if (!(category.get(field) instanceof String value)
                            || value.isBlank()) {
                        throw new IOException(
                                "Rules category field must be non-blank text: "
                                        + field);
                    }
                }
                Material material = Material.matchMaterial(
                        String.valueOf(category.get("material")));
                if (material == null || !material.isItem()
                        || material.isAir()) {
                    throw new IOException(
                            "Rules category material is invalid: "
                                    + category.get("material"));
                }
                Object rawRules = category.get("rules");
                if (!(rawRules instanceof List<?> rules)
                        || rules.stream().anyMatch(value ->
                        !(value instanceof String))) {
                    throw new IOException(
                            "Rules category entries must be a text list.");
                }
            }
        }
        messages(candidate);
        return candidate;
    }

    private static void validateEntryMenu(
            YamlConfiguration candidate,
            String root,
            String entries
    ) throws IOException {
        int size = optionalSize(candidate, root + ".size", 27);
        validateEntries(candidate, root + "." + entries, size);
        validateOptionalItem(candidate, root + ".close", size);
        validateOptionalItem(candidate, root + ".filler", size);
    }

    private static void validateEntries(
            YamlConfiguration candidate,
            String root,
            int size
    ) throws IOException {
        ConfigurationSection entries = candidate.getConfigurationSection(root);
        if (entries == null) {
            return;
        }
        Set<Integer> occupied = new LinkedHashSet<>();
        for (String id : entries.getKeys(false)) {
            String path = root + "." + id;
            validateOptionalItem(candidate, path, size);
            if (candidate.getBoolean(path + ".enabled", true)
                    && candidate.contains(path + ".slot")) {
                int slot = candidate.getInt(path + ".slot");
                if (!occupied.add(slot)) {
                    throw new IOException(
                            "Enabled GUI entries cannot share slot " + slot
                                    + " under " + root + ".");
                }
            }
            if (candidate.contains(path + ".command")
                    && !candidate.isString(path + ".command")) {
                throw new IOException("GUI command must be text: " + path);
            }
        }
    }

    private static void validateOptionalItem(
            YamlConfiguration candidate,
            String path,
            int size
    ) throws IOException {
        if (!candidate.contains(path)) {
            return;
        }
        if (candidate.contains(path + ".enabled")
                && !candidate.isBoolean(path + ".enabled")) {
            throw new IOException("GUI enabled flag must be boolean: " + path);
        }
        if (candidate.contains(path + ".slot")) {
            GuiConfigValidation.slot(candidate, path + ".slot", size);
        }
        GuiConfigValidation.item(candidate, path);
    }

    private static void validateNamedSlots(
            YamlConfiguration candidate,
            String root,
            int size,
            boolean unique
    ) throws IOException {
        ConfigurationSection slots = candidate.getConfigurationSection(root);
        if (slots == null) {
            return;
        }
        Set<Integer> occupied = new LinkedHashSet<>();
        for (String id : slots.getKeys(false)) {
            String path = root + "." + id;
            GuiConfigValidation.slot(candidate, path, size);
            if (unique && !occupied.add(candidate.getInt(path))) {
                throw new IOException(
                        "GUI named slots must be unique under " + root + ".");
            }
        }
    }

    private static void validateItems(
            YamlConfiguration candidate,
            String root
    ) throws IOException {
        ConfigurationSection items = candidate.getConfigurationSection(root);
        if (items == null) {
            return;
        }
        for (String id : items.getKeys(false)) {
            GuiConfigValidation.item(candidate, root + "." + id);
        }
    }

    private static int optionalSize(
            YamlConfiguration candidate,
            String path,
            int fallback
    ) throws IOException {
        return candidate.contains(path)
                ? GuiConfigValidation.inventorySize(candidate, path)
                : fallback;
    }

    private static void boundedLong(
            YamlConfiguration candidate,
            String path,
            long minimum,
            long maximum
    ) throws IOException {
        Object raw = candidate.get(path);
        if (!(raw instanceof Number value)) {
            throw new IOException("Expected an integer value: " + path);
        }
        double decimal = value.doubleValue();
        long integral = value.longValue();
        if (!Double.isFinite(decimal)
                || decimal != integral
                || integral < minimum
                || integral > maximum) {
            throw new IOException("Integer value is outside its bounds: " + path);
        }
    }

    private static void textList(
            YamlConfiguration candidate,
            String path
    ) throws IOException {
        Object raw = candidate.get(path);
        if (raw == null) {
            return;
        }
        if (!(raw instanceof List<?> values)
                || values.stream().anyMatch(value -> !(value instanceof String))) {
            throw new IOException("Expected a text list: " + path);
        }
    }

    private static void messages(YamlConfiguration candidate)
            throws IOException {
        ConfigurationSection messages = candidate.getConfigurationSection(
                "messages");
        if (messages == null) {
            return;
        }
        for (String key : messages.getKeys(false)) {
            if (!candidate.isString("messages." + key)) {
                throw new IOException(
                        "This feature's message entries must be text: " + key);
            }
        }
    }
}
