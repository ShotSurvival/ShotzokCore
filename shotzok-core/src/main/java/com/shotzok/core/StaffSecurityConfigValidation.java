package com.shotzok.core;

import com.shotzok.core.gui.GuiConfigValidation;
import com.shotzok.core.sound.ConfiguredSoundAdapter;
import java.io.IOException;
import java.net.URI;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/** Typed publication checks for the Phase C5 public owner config surfaces. */
public final class StaffSecurityConfigValidation {
    private StaffSecurityConfigValidation() {
    }

    public static YamlConfiguration adminPanel(YamlConfiguration candidate)
            throws IOException {
        boundedInteger(candidate, "security.remember-minutes", 1, 525_600);
        boundedInteger(candidate, "security.key-length", 8, 128);
        boundedInteger(candidate, "security.max-failed-attempts", 1, 100);
        boundedInteger(candidate, "security.failed-attempt-cooldown-seconds", 5, 86_400);
        optionalBoolean(candidate, "security.enabled");
        optionalBoolean(candidate, "security.expire-on-logout");
        optionalBoolean(candidate, "security.log-failed-attempts");
        optionalBoolean(candidate, "audit.enabled");
        menus(candidate, "menus");
        sounds(candidate, "sounds");
        messages(candidate, "messages");
        return candidate;
    }

    public static YamlConfiguration modPanel(YamlConfiguration candidate)
            throws IOException {
        boundedInteger(candidate, "input.timeout-seconds", 10, 300);
        optionalBoolean(candidate, "safety.allow-self-actions");
        optionalBoolean(candidate, "logging.enabled");
        for (String path : List.of(
                "freeze.clear-on-quit",
                "freeze.cancel-teleport",
                "freeze.cancel-damage",
                "freeze.allow-commands",
                "freeze.remind-on-move")) {
            optionalBoolean(candidate, path);
        }
        textList(candidate, "freeze.allowed-commands", false);
        textList(candidate, "litebans.ban-reasons", false);
        textList(candidate, "litebans.mute-reasons", false);
        optionalText(candidate, "litebans.ban-command");
        optionalText(candidate, "litebans.mute-command");
        signModeration(candidate);
        if (candidate.contains("helper-panel")) {
            if (!candidate.isConfigurationSection("helper-panel")) throw new IOException("helper-panel must be a mapping.");
            optionalBoolean(candidate, "helper-panel.enabled");
            optionalText(candidate, "helper-panel.access-permission");
            String permission = candidate.getString("helper-panel.access-permission", "shotzokcore.reports.staff");
            if (permission.isBlank()) throw new IOException("helper-panel.access-permission must not be blank.");
            validatePermission(permission, "helper-panel.access-permission");
            menus(candidate, "helper-panel.menus");
            item(candidate, "helper-panel.reports-back", 54);
        }
        menus(candidate, "menus");
        sounds(candidate, "sounds");
        messages(candidate, "messages");
        return candidate;
    }

    private static void signModeration(YamlConfiguration candidate)
            throws IOException {
        String root = "sign-moderation";
        if (!candidate.contains(root)) {
            return;
        }
        ConfigurationSection section = candidate.getConfigurationSection(root);
        if (section == null) {
            throw new IOException(root + " must be a mapping.");
        }
        optionalBoolean(section, "enabled");
        optionalText(section, "bypass-permission");
        optionalText(section, "notify-permission");
        optionalText(section, "replacement");
        validatePermission(section.getString("bypass-permission", ""),
                root + ".bypass-permission");
        validatePermission(section.getString("notify-permission", ""),
                root + ".notify-permission");
        if (section.getString("replacement", "").length() > 32) {
            throw new IOException(root + ".replacement is too long.");
        }
        textList(section, "advertising-allowed-hosts", false);
        for (String host : section.getStringList("advertising-allowed-hosts")) {
            if (!host.matches("(?i)[a-z0-9.-]{1,253}")) {
                throw new IOException("Invalid allowed advertising host: " + host);
            }
        }
        optionalText(section, "messages.player-notice");
        optionalText(section, "messages.staff-alert");

        ConfigurationSection rules = section.getConfigurationSection("rules");
        if (section.contains("rules") && rules == null) {
            throw new IOException(root + ".rules must be a mapping.");
        }
        if (rules == null) {
            return;
        }
        if (rules.getKeys(false).size() > 64) {
            throw new IOException(root + ".rules has too many entries.");
        }
        Set<Integer> priorities = new HashSet<>();
        for (String id : rules.getKeys(false)) {
            if (!id.matches("[a-z0-9_-]{1,32}")) {
                throw new IOException("Invalid sign moderation rule id: " + id);
            }
            ConfigurationSection rule = rules.getConfigurationSection(id);
            if (rule == null) {
                throw new IOException(root + ".rules." + id + " must be a mapping.");
            }
            optionalBoolean(rule, "enabled");
            boundedInteger(rule, "priority", -1_000_000, 1_000_000);
            int priority = rule.getInt("priority", 0);
            if (!priorities.add(priority)) {
                throw new IOException("Sign moderation priorities must be unique.");
            }
            requiredEnum(rule, "detection", Set.of("TERMS", "ADVERTISING"));
            requiredEnum(rule, "action", Set.of("BAN", "MUTE"));
            optionalText(rule, "template");
            String template = rule.getString("template", "");
            if (!template.matches("[A-Za-z0-9_/-]{1,64}")) {
                throw new IOException("Invalid LiteBans template in sign rule: " + id);
            }
            textList(rule, "terms", false);
            if (rule.getStringList("terms").size() > 256) {
                throw new IOException("Too many terms in sign rule: " + id);
            }
            for (String term : rule.getStringList("terms")) {
                if (term.isBlank() || term.length() > 96
                        || term.indexOf('\n') >= 0 || term.indexOf('\r') >= 0) {
                    throw new IOException("Invalid term in sign rule: " + id);
                }
            }
        }
    }

    private static void validatePermission(String value, String path)
            throws IOException {
        if (!value.isBlank() && !value.matches("[a-z0-9.*_-]{1,128}")) {
            throw new IOException("Invalid permission: " + path);
        }
    }

    private static void requiredEnum(
            ConfigurationSection section,
            String path,
            Set<String> allowed
    ) throws IOException {
        optionalText(section, path);
        String value = section.getString(path, "").toUpperCase(Locale.ROOT);
        if (!allowed.contains(value)) {
            throw new IOException("Invalid value for " + path + ": " + value);
        }
    }

    public static YamlConfiguration reports(YamlConfiguration candidate)
            throws IOException {
        boundedInteger(candidate, "cooldown-seconds", 0, 86_400);
        boundedInteger(candidate, "duplicate-window-seconds", 0, 604_800);
        boundedInteger(candidate, "limits.minimum-details", 1, 10_000);
        boundedInteger(candidate, "limits.details", 1, 100_000);
        boundedInteger(candidate, "limits.evidence", 1, 10_000);
        webhook(candidate, "webhooks.report");
        webhook(candidate, "webhooks.bug");

        int categorySize = 27;
        if (candidate.contains("category-gui.close-slot")) {
            GuiConfigValidation.slot(candidate, "category-gui.close-slot", categorySize);
        }
        item(candidate, "category-gui.close", categorySize);
        item(candidate, "category-gui.filler", categorySize);
        item(candidate, "staff-gui.close", 54);
        item(candidate, "staff-gui.filler", 54);
        textList(candidate, "staff-gui.entry-lore", true);
        textList(candidate, "staff-gui.detail-lore", true);
        for (String type : List.of("report", "bug")) {
            ConfigurationSection categories = candidate
                    .getConfigurationSection("categories." + type);
            if (categories == null) {
                continue;
            }
            for (String id : categories.getKeys(false)) {
                String path = "categories." + type + "." + id;
                if (!candidate.isConfigurationSection(path)) {
                    throw new IOException("Report category must be a mapping: " + path);
                }
                GuiConfigValidation.material(candidate, path + ".material");
                GuiConfigValidation.slot(candidate, path + ".slot", categorySize);
                optionalText(candidate, path + ".name");
                textList(candidate, path + ".lore", true);
            }
        }
        sounds(candidate, "sounds");
        messages(candidate, "messages");
        return candidate;
    }

    public static YamlConfiguration maintenance(YamlConfiguration candidate)
            throws IOException {
        optionalBoolean(candidate, "enabled");
        optionalBoolean(candidate, "bypass-op");
        optionalBoolean(candidate, "motd.enabled");
        textList(candidate, "allowed-players", false);
        ConfigurationSection names = candidate.getConfigurationSection(
                "allowed-player-names");
        if (candidate.contains("allowed-player-names") && names == null) {
            throw new IOException("allowed-player-names must be a mapping.");
        }
        if (names != null) {
            for (String key : names.getKeys(false)) {
                optionalText(names, key);
            }
        }
        messages(candidate, "messages");
        return candidate;
    }

    public static YamlConfiguration vanish(YamlConfiguration candidate)
            throws IOException {
        optionalBoolean(candidate, "feedback.use-actionbar");
        boundedInteger(candidate, "feedback.cooldown-millis", 0, 60_000);
        optionalBoolean(candidate, "mob-spawning.disable-while-vanished");
        if (candidate.contains("staff-heads") && !candidate.isConfigurationSection("staff-heads")) {
            throw new IOException("staff-heads must be a YAML mapping.");
        }
        optionalBoolean(candidate, "staff-heads.enabled");
        int size = candidate.contains("menu.size")
                ? GuiConfigValidation.inventorySize(candidate, "menu.size")
                : 27;
        item(candidate, "menu.filler", size);
        for (String path : List.of("menu.vanish-toggle", "menu.reconnect-toggle",
                "menu.combat-toggle", "menu.build-toggle", "menu.items-toggle")) {
            if (candidate.contains(path + ".slot")) {
                GuiConfigValidation.slotOrHidden(candidate, path + ".slot", size);
            }
            for (String material : List.of("enabled-material", "disabled-material")) {
                if (candidate.contains(path + "." + material)) {
                    GuiConfigValidation.material(candidate, path + "." + material);
                }
            }
            optionalText(candidate, path + ".name");
            textList(candidate, path + ".lore", true);
        }
        sounds(candidate, "sounds");
        messages(candidate, "messages");
        return candidate;
    }

    public static YamlConfiguration afkRewards(YamlConfiguration candidate) throws IOException {
        for (String root : List.of("rewards", "messages")) {
            if (candidate.contains(root) && !candidate.isConfigurationSection(root)) {
                throw new IOException(root + " must be a YAML mapping.");
            }
        }
        boundedInteger(candidate, "config-version", 1, 1);
        optionalBoolean(candidate, "enabled");
        optionalBoolean(candidate, "rewards.enabled");
        optionalText(candidate, "rewards.currency");
        if (!"keys".equals(candidate.getString("rewards.currency", "keys"))) {
            throw new IOException("AFK rewards must use ExcellentEconomy keys.");
        }
        boundedInteger(candidate, "rewards.interval-seconds", 1, 3_600);
        boundedNumber(candidate, "rewards.afk-normal-amount", 0D, 1_000_000_000D);
        boundedNumber(candidate, "rewards.passive-ranked-amount", 0D, 1_000_000_000D);
        boundedInteger(candidate, "rewards.failure-retry-seconds", 1, 300);
        textList(candidate, "rewards.rank-permissions", false);
        for (String key : List.of("actionbar-countdown", "actionbar-payout", "actionbar-failed")) {
            optionalText(candidate, "rewards." + key);
        }
        validateAreas(candidate);
        messages(candidate, "messages");
        return candidate;
    }

    private static void menus(YamlConfiguration candidate, String root)
            throws IOException {
        ConfigurationSection menus = candidate.getConfigurationSection(root);
        if (menus == null) {
            return;
        }
        for (String menuId : menus.getKeys(false)) {
            String menuPath = root + "." + menuId;
            ConfigurationSection menu = candidate.getConfigurationSection(menuPath);
            if (menu == null || !candidate.contains(menuPath + ".size")) {
                continue;
            }
            int size = GuiConfigValidation.inventorySize(candidate, menuPath + ".size");
            for (String path : menu.getKeys(true)) {
                String full = menuPath + "." + path;
                if (path.endsWith(".slot") || path.equals("slot")) {
                    GuiConfigValidation.slot(candidate, full, size);
                } else if (path.endsWith("-slots")) {
                    GuiConfigValidation.slots(candidate, full, size);
                } else if (path.endsWith(".material") || path.equals("material")
                        || path.endsWith("-material")) {
                    GuiConfigValidation.material(candidate, full);
                } else if (path.endsWith(".lore") || path.equals("lore")) {
                    textList(candidate, full, true);
                }
            }
        }
    }

    private static void item(
            YamlConfiguration candidate,
            String path,
            int inventorySize
    ) throws IOException {
        if (!candidate.contains(path)) {
            return;
        }
        optionalBoolean(candidate, path + ".enabled");
        if (candidate.contains(path + ".slot")) {
            GuiConfigValidation.slot(candidate, path + ".slot", inventorySize);
        }
        if (candidate.contains(path + ".material")) {
            GuiConfigValidation.material(candidate, path + ".material");
        }
        optionalText(candidate, path + ".name");
        if (candidate.contains(path + ".lore")) {
            textList(candidate, path + ".lore", true);
        }
    }

    private static void sounds(YamlConfiguration candidate, String root)
            throws IOException {
        ConfigurationSection sounds = candidate.getConfigurationSection(root);
        if (sounds == null) {
            return;
        }
        for (String key : sounds.getKeys(false)) {
            ConfiguredSoundAdapter.read(candidate, root + "." + key);
        }
    }

    private static void messages(YamlConfiguration candidate, String root)
            throws IOException {
        ConfigurationSection messages = candidate.getConfigurationSection(root);
        if (messages == null) {
            return;
        }
        for (String key : messages.getKeys(false)) {
            Object value = messages.get(key);
            if (value instanceof String) {
                continue;
            }
            if (value instanceof List<?>) {
                textList(messages, key, false);
                continue;
            }
            throw new IOException("Message must be text or a text list: " + root + "." + key);
        }
    }

    private static void webhook(YamlConfiguration candidate, String path)
            throws IOException {
        optionalText(candidate, path + ".environment");
        optionalText(candidate, path + ".url");
        String environment = candidate.getString(path + ".environment", "");
        if (!environment.isBlank()
                && !environment.matches("[A-Z_][A-Z0-9_]{0,127}")) {
            throw new IOException("Webhook environment name is invalid: " + path);
        }
        String url = candidate.getString(path + ".url", "");
        if (url.isBlank()) {
            return;
        }
        try {
            URI uri = URI.create(url.trim());
            if (!"https".equalsIgnoreCase(uri.getScheme())
                    || uri.getHost() == null) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException exception) {
            throw new IOException("Webhook fallback must be a valid HTTPS URL: " + path);
        }
    }

    private static void validateAreas(YamlConfiguration candidate)
            throws IOException {
        ConfigurationSection areas = candidate.getConfigurationSection("areas");
        if (candidate.contains("areas") && areas == null) {
            throw new IOException("areas must be a YAML mapping.");
        }
        if (areas == null) {
            return;
        }
        for (String id : areas.getKeys(false)) {
            String path = "areas." + id;
            if (!id.matches("[a-z0-9_-]{1,32}")
                    || !candidate.isConfigurationSection(path)) {
                throw new IOException("AFK area identifier is invalid: " + id);
            }
            optionalBoolean(candidate, path + ".enabled");
            optionalText(candidate, path + ".world");
            if (candidate.getString(path + ".world", "").isBlank()) {
                throw new IOException("AFK area world is required: " + id);
            }
        for (String coordinate : List.of(
                    "min.x", "min.y", "min.z",
                    "max.x", "max.y", "max.z")) {
                if (!candidate.contains(path + "." + coordinate)) {
                    throw new IOException(
                            "AFK area coordinate is required: " + path + "." + coordinate);
                }
                boundedInteger(candidate, path + "." + coordinate,
                        Integer.MIN_VALUE, Integer.MAX_VALUE);
            }
        }
    }

    private static void textList(
            ConfigurationSection candidate,
            String path,
            boolean allowLegacyNull
    ) throws IOException {
        if (!candidate.contains(path)) {
            return;
        }
        Object raw = candidate.get(path);
        if (!(raw instanceof List<?> values)) {
            throw new IOException("Expected a text list: " + path);
        }
        if (values.stream().anyMatch(value ->
                !(value instanceof String) && !(allowLegacyNull && value == null))) {
            throw new IOException("Expected only text entries: " + path);
        }
    }

    private static void optionalBoolean(ConfigurationSection candidate, String path)
            throws IOException {
        if (candidate.contains(path) && !candidate.isBoolean(path)) {
            throw new IOException("Expected a boolean: " + path);
        }
    }

    private static void optionalText(ConfigurationSection candidate, String path)
            throws IOException {
        if (candidate.contains(path) && !candidate.isString(path)) {
            throw new IOException("Expected text: " + path);
        }
    }

    private static void boundedInteger(
            ConfigurationSection candidate,
            String path,
            int minimum,
            int maximum
    ) throws IOException {
        if (!candidate.contains(path)) {
            return;
        }
        Object raw = candidate.get(path);
        if (!(raw instanceof Number value)) {
            throw new IOException("Expected an integer: " + path);
        }
        double decimal = value.doubleValue();
        long integral = value.longValue();
        if (!Double.isFinite(decimal) || decimal != integral
                || integral < minimum || integral > maximum) {
            throw new IOException("Integer is outside its safe bounds: " + path);
        }
    }

    private static void boundedNumber(
            ConfigurationSection candidate,
            String path,
            double minimum,
            double maximum
    ) throws IOException {
        if (!candidate.contains(path)) {
            return;
        }
        Object raw = candidate.get(path);
        if (!(raw instanceof Number value)) {
            throw new IOException("Expected a number: " + path);
        }
        double decimal = value.doubleValue();
        if (!Double.isFinite(decimal) || decimal < minimum || decimal > maximum) {
            throw new IOException("Number is outside its safe bounds: " + path);
        }
    }
}
