package com.shotzok.analytics;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/** Optional additions retain bundled fallbacks for existing owner files without replacing their text. */
public record AnalyticsDashboardSettings(boolean enabled, boolean excludeStaff, int idleSeconds,
        double lagMspt, int highPingMs, String staffPermission, String title, int refreshSlot, int closeSlot, int loreWidth,
        List<Integer> contentSlots, Map<String, Page> pages, Map<String, Material> controls, Map<String, String> texts,
        Map<String, String> actionLabels, Map<String, String> reasonLabels, AlertRules alerts,
        List<AnalyticsSettings.Field> reportFields) {
    public static final List<String> PAGES = List.of("overview", "players", "economy", "features", "onboarding", "health", "updates");
    /** Code-level defaults for keys newer than the shipped analytics.yml; an owner value always wins. */
    static final int DEFAULT_HIGH_PING_MS = 250, DEFAULT_ALERT_PING_P95_MS = 200, DEFAULT_ALERT_PING_INCREASE_MS = 75;
    static final Map<String, String> CODE_TEXTS = Map.of(
            "ping-value", "%value% ms",
            "ping-field-name", "Network latency (ping)",
            "ping-field-value", "Mean ping: %ping_mean% | typical p95: %ping_percentile% (previous %ping_percentile_previous%, change %ping_percentile_change%)\n"
                    + "Worst minute p95: %ping_percentile_max%\nMinutes with p95 at or above %ping_threshold% ms: %ping_high_minutes%/%ping_samples%\n"
                    + "Exits within 2 minutes of a high-ping minute: %ping_exits%/%ping_exit_total%\n"
                    + "Ping is each connection's round trip; it can spike on teleports and chunk loading while MSPT stays low.",
            "alert-ping", "Ping p95: %current% ms vs %previous% ms (+%increase% ms, %samples% sampled minutes). "
                    + "MSPT can look normal: check the host network, proxy and chunk sending.",
            "recovery-ping", "Ping p95 is back below the alert threshold.");
    public record Page(String label, int slot, Material material, List<AnalyticsSettings.Field> fields) {
        public Page { fields = List.copyOf(fields); }
    }
    public record AlertRules(boolean enabled, int intervalMinutes, int cooldownMinutes, int minimumSessions,
            int minimumSamples, int bounceIncreasePoints, int onlineDropPercent,
            int moneyIncreasePercent, long minimumCreatedCents, int pingP95Ms, int pingIncreaseMs) { }
    public AnalyticsDashboardSettings {
        contentSlots = List.copyOf(contentSlots); pages = Map.copyOf(pages); texts = Map.copyOf(texts);
        controls = Map.copyOf(controls);
        actionLabels = Map.copyOf(actionLabels); reasonLabels = Map.copyOf(reasonLabels);
        reportFields = List.copyOf(reportFields);
    }
    public String text(String key) { return texts.getOrDefault(key, ""); }
    public String action(String key) { return actionLabels.getOrDefault(key, key); }
    public String reason(String key) { return reasonLabels.getOrDefault(key, key); }

    static AnalyticsDashboardSettings decode(YamlConfiguration owner) throws IOException {
        YamlConfiguration merged = new YamlConfiguration();
        try (var source = AnalyticsDashboardSettings.class.getResourceAsStream("/analytics.yml")) {
            if (source == null) throw new IOException("Bundled analytics.yml is missing");
            var defaults = YamlConfiguration.loadConfiguration(new InputStreamReader(source, StandardCharsets.UTF_8));
            merged.setDefaults(defaults);
            // Bukkit's getString(path, fallback) bypasses configured defaults. Materialize only
            // this private copy so shared GUI validation sees the same fallback as typed reads.
            for (var entry : defaults.getValues(true).entrySet())
                if (!(entry.getValue() instanceof ConfigurationSection)) merged.set(entry.getKey(), entry.getValue());
        }
        ConfigurationSection section = owner.getConfigurationSection("dashboard");
        if (owner.contains("dashboard") && section == null) throw new IOException("analytics.yml dashboard must be a mapping");
        if (section != null) for (var e : section.getValues(true).entrySet())
            if (!(e.getValue() instanceof ConfigurationSection)) merged.set("dashboard." + e.getKey(), e.getValue());
        var occupied = new java.util.HashSet<Integer>();
        var pages = new LinkedHashMap<String, Page>();
        for (String key : PAGES) {
            String path = "dashboard.pages." + key;
            int slot = number(merged, path + ".slot", 0, 53);
            unique(occupied, slot);
            com.shotzok.core.gui.GuiConfigValidation.material(merged, path + ".material");
            Material material = Material.matchMaterial(merged.getString(path + ".material", ""));
            var fields = new ArrayList<AnalyticsSettings.Field>();
            if (!(merged.get(path + ".fields") instanceof List<?> rawFields)) throw new IOException(path + ".fields must be a list");
            for (Object rawField : rawFields) {
                if (!(rawField instanceof Map<?, ?> field)) throw new IOException(path + ".fields must contain mappings");
                if (!(field.get("name") instanceof String name) || !(field.get("value") instanceof String value)
                        || name.length() > 256 || value.length() > 1024) throw new IOException(path + ".fields requires bounded name/value strings");
                fields.add(new AnalyticsSettings.Field(key + "-" + fields.size(), name, value, false));
            }
            pages.put(key, new Page(label(merged, path + ".label", 80), slot, material, fields));
        }
        int refresh = number(merged, "dashboard.refresh-slot", 0, 53), close = number(merged, "dashboard.close-slot", 0, 53);
        unique(occupied, refresh); unique(occupied, close);
        // The four period selectors have configurable starting position, through their text keys below.
        int periodStart = number(merged, "dashboard.period-start-slot", 0, 50);
        for (int i = 0; i < 4; i++) unique(occupied, periodStart + i);
        if (!(merged.get("dashboard.content-slots") instanceof List<?> rawSlots)
                || rawSlots.stream().anyMatch(v -> !(v instanceof Integer))) throw new IOException("dashboard.content-slots requires integers");
        List<Integer> content = merged.getIntegerList("dashboard.content-slots");
        if (content.isEmpty() || content.size() > 25) throw new IOException("dashboard.content-slots needs 1-25 slots");
        for (Integer slot : content) {
            if (slot < 0 || slot > 53) throw new IOException("Invalid dashboard content slot");
            unique(occupied, slot);
        }
        if (pages.values().stream().anyMatch(p -> p.fields().size() > content.size())) throw new IOException("Too many dashboard fields for content-slots");
        Map<String, String> texts = strings(merged, "dashboard.texts");
        CODE_TEXTS.forEach(texts::putIfAbsent);
        texts.put("period-start-slot", Integer.toString(periodStart));
        for (String key : PAGES) pages.put(key, withPing(pages.get(key), key, content.size(), texts));
        String staff = label(merged, "dashboard.staff-permission", 128);
        if (!staff.matches("[a-z0-9_.-]+")) throw new IOException("Invalid dashboard.staff-permission");
        var alerts = new AlertRules(bool(merged, "dashboard.alerts.enabled"),
                number(merged, "dashboard.alerts.interval-minutes", 5, 1440),
                number(merged, "dashboard.alerts.cooldown-minutes", 5, 10080),
                number(merged, "dashboard.alerts.minimum-sessions", 5, 10000),
                number(merged, "dashboard.alerts.minimum-samples", 5, 1440),
                number(merged, "dashboard.alerts.bounce-increase-points", 1, 100),
                number(merged, "dashboard.alerts.online-drop-percent", 1, 100),
                number(merged, "dashboard.alerts.money-increase-percent", 1, 10000),
                number(merged, "dashboard.alerts.minimum-created-cents", 1, Integer.MAX_VALUE),
                optionalNumber(merged, "dashboard.alerts.ping-p95-ms", DEFAULT_ALERT_PING_P95_MS, 20, 60_000),
                optionalNumber(merged, "dashboard.alerts.ping-increase-ms", DEFAULT_ALERT_PING_INCREASE_MS, 1, 60_000));
        var controls = new LinkedHashMap<String, Material>();
        for (String key : List.of("period", "refresh", "close")) {
            com.shotzok.core.gui.GuiConfigValidation.material(merged, "dashboard.controls." + key);
            Material material = Material.matchMaterial(label(merged, "dashboard.controls." + key, 80));
            controls.put(key, material);
        }
        for (String key : List.of("refresh", "page-title", "alert-title", "recovery-title"))
            if (texts.getOrDefault(key, "").isBlank()) throw new IOException("dashboard.texts." + key + " must not be blank");
        return new AnalyticsDashboardSettings(bool(merged, "dashboard.enabled"), bool(merged, "dashboard.exclude-staff"),
                number(merged, "dashboard.idle-seconds", 30, 3600), number(merged, "dashboard.lag-mspt", 10, 1000),
                optionalNumber(merged, "dashboard.high-ping-ms", DEFAULT_HIGH_PING_MS, 20, 60_000), staff, label(merged, "dashboard.title", 128), refresh, close,
                number(merged, "dashboard.lore-width", 24, 100), content, pages, controls, texts,
                strings(merged, "dashboard.action-labels"), strings(merged, "dashboard.reason-labels"), alerts,
                reportFields(merged));
    }

    /** Extra fields for scheduled Discord reports; an explicit empty list disables them. */
    private static List<AnalyticsSettings.Field> reportFields(YamlConfiguration config) throws IOException {
        String path = "dashboard.report-fields";
        if (!(config.get(path) instanceof List<?> rawFields) || rawFields.size() > 10) {
            throw new IOException(path + " must be a list of at most 10 fields");
        }
        var fields = new ArrayList<AnalyticsSettings.Field>();
        for (Object raw : rawFields) {
            if (!(raw instanceof Map<?, ?> field)
                    || !(field.get("name") instanceof String name) || name.isBlank() || name.length() > 256
                    || !(field.get("value") instanceof String value) || value.isBlank() || value.length() > 1024
                    || !(field.get("inline") instanceof Boolean inline)) {
                throw new IOException(path + " requires bounded name/value strings and inline booleans");
            }
            fields.add(new AnalyticsSettings.Field("report-" + fields.size(), name, value, inline));
        }
        return fields;
    }

    /**
     * Places the code-default ping field directly after the page's MSPT lag field, so the owner's
     * existing analytics.yml gains ping figures without a config change. Skipped when the page
     * already shows a ping placeholder (the owner placed them), has no MSPT field (including an
     * explicitly empty field list), has no free content slot, or ping-field-name is blank.
     */
    private static Page withPing(Page page, String key, int slots, Map<String, String> texts) throws IOException {
        String name = texts.getOrDefault("ping-field-name", ""), value = texts.getOrDefault("ping-field-value", "");
        if (name.length() > 256 || value.length() > 1024) throw new IOException("dashboard.texts.ping-field-name/value exceed 256/1024 characters");
        var fields = page.fields();
        if (name.isBlank() || value.isBlank() || fields.size() >= slots
                || fields.stream().anyMatch(f -> (f.name() + f.value()).contains("%ping_"))) return page;
        for (int i = 0; i < fields.size(); i++) {
            String text = fields.get(i).name() + fields.get(i).value();
            if (!text.contains("%mspt%") && !text.contains("%lag_samples%")) continue;
            var copy = new ArrayList<>(fields);
            copy.add(i + 1, new AnalyticsSettings.Field(key + "-ping", name, value, false));
            return new Page(page.label(), page.slot(), page.material(), copy);
        }
        return page;
    }

    /** A key newer than the shipped file: absent uses the code default, present is validated like the rest. */
    private static int optionalNumber(ConfigurationSection c, String path, int fallback, int min, int max) throws IOException {
        return c.get(path) == null ? fallback : number(c, path, min, max);
    }

    private static void unique(java.util.Set<Integer> slots, int slot) throws IOException {
        if (!slots.add(slot)) throw new IOException("Overlapping dashboard slot " + slot);
    }
    private static String label(ConfigurationSection c, String path, int limit) throws IOException {
        if (!(c.get(path) instanceof String s) || s.isBlank() || s.length() > limit) throw new IOException("Invalid " + path);
        return s;
    }
    private static int number(ConfigurationSection c, String path, int min, int max) throws IOException {
        Object value = c.get(path);
        if (!(value instanceof Integer n) || n < min || n > max) throw new IOException("Invalid " + path);
        return n;
    }
    private static boolean bool(ConfigurationSection c, String path) throws IOException {
        if (!(c.get(path) instanceof Boolean b)) throw new IOException("Invalid " + path);
        return b;
    }
    private static Map<String, String> strings(ConfigurationSection c, String path) throws IOException {
        var result = new LinkedHashMap<String, String>();
        var defaults = c.getDefaultSection().getConfigurationSection(path);
        if (defaults != null) for (String key : defaults.getKeys(false)) result.put(key, defaults.getString(key, ""));
        var section = c.getConfigurationSection(path);
        if (section != null) for (String key : section.getKeys(false)) {
            if (!(section.get(key) instanceof String s) || s.length() > 2048) throw new IOException("Invalid " + path + "." + key);
            result.put(key, s);
        }
        return result;
    }
}
