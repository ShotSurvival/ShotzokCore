package com.shotzok.discord;

import com.shotzok.core.StrictYamlConfigLoader;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Function;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/** Startup-only, whole-document owner authority. No defaults merge. */
public final class DiscordConfig {
    private final YamlConfiguration yaml;
    private DiscordConfig(YamlConfiguration yaml) { this.yaml = yaml; }
    public static DiscordConfig load(Path path) throws IOException { return read(StrictYamlConfigLoader.load(path, 150_000).yaml()); }
    public static DiscordConfig read(YamlConfiguration yaml) {
        if (yaml.getInt("config-version") != 1) throw new IllegalArgumentException("Unsupported Discord config version");
        DiscordConfig config = new DiscordConfig(yaml);
        String variable = config.tokenEnvironmentVariable();
        if (!variable.isEmpty() && !variable.matches("[A-Z][A-Z0-9_]{1,80}")) throw new IllegalArgumentException("Invalid Discord token environment variable");
        if (yaml.contains("token") && !yaml.isString("token")) throw new IllegalArgumentException("Discord token must be a quoted string");
        if (yaml.contains("bot-token")) throw new IllegalArgumentException("Use token for the Discord bot credential");
        if (config.enabled()) DiscordStore.snowflake(config.guild());
        for (String key : List.of("reports", "bugs", "dupes", "status", "reviews", "analytics")) {
            if (!config.channel(key).isBlank()) DiscordStore.snowflake(config.channel(key));
        }
        config.roles().forEach(DiscordStore::snowflake);
        config.roleMappings();
        if (yaml.contains("role-sync.interval-seconds")) config.bounded("role-sync.interval-seconds", 15, 3600);
        for (String key : List.of("style.colour", "style.warning-colour", "style.closed-colour")) config.colour(key);
        for (String state : List.of("playable", "maintenance", "restarting", "stopping")) config.statusColour(state);
        config.bounded("sync-seconds", 5, 300); config.bounded("page-size", 1, 15);
        if (yaml.contains("auction-page-size")) config.bounded("auction-page-size", 1, 15);
        config.bounded("link-expiry-seconds", 60, 600); config.bounded("unlink-cooldown-seconds", 60, 86400);
        config.bounded("interaction-cooldown-seconds", 1, 30); config.bounded("confirmation-expiry-seconds", 15, 120);
        for (String feature : List.of("auction-watchlists", "event-alerts", "personal-notifications", "message-reports")) {
            String path = "features." + feature;
            if (yaml.contains(path) && !yaml.isBoolean(path)) throw new IllegalArgumentException("Invalid Discord feature toggle: " + path);
        }
        String reportCommand = config.text("commands.report-message", "Report message");
        if (reportCommand.isBlank() || reportCommand.length() > 32) throw new IllegalArgumentException("Invalid report message command name");
        for (String key : config.keys("commands")) {
            String value = config.text("commands." + key);
            if (value.isBlank() || value.length() > 100) throw new IllegalArgumentException("Invalid Discord command description: " + key);
        }
        for (String key : config.keys("embeds")) {
            if (config.text("embeds." + key + ".title").isBlank()) throw new IllegalArgumentException("Missing Discord embed title: " + key);
            if (config.keys("embeds." + key + ".fields").size() > 25) throw new IllegalArgumentException("Too many Discord fields");
        }
        return config;
    }
    public boolean enabled() { return yaml.getBoolean("enabled", false); }
    String token(Function<String, String> environment) {
        String configured = text("token").strip();
        if (!configured.isEmpty()) return configured;
        String variable = tokenEnvironmentVariable();
        if (variable.isEmpty()) return "";
        String value = environment.apply(variable);
        return value == null ? "" : value.strip();
    }
    private String tokenEnvironmentVariable() { return yaml.getString("token-environment-variable", "SHOTSURVIVAL_DISCORD_TOKEN").strip(); }
    public String guild() { return text("guild-id"); }
    public String channel(String type) { return text("channels." + type); }
    public Set<String> roles() { return Set.copyOf(yaml.getStringList("staff-role-ids")); }
    List<RoleMapping> roleMappings() {
        List<RoleMapping> result = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (String name : keys("role-sync.mappings")) {
            String root = "role-sync.mappings." + name;
            String role = text(root + ".role-id").strip();
            if (role.isEmpty()) continue;
            DiscordStore.snowflake(role);
            String permission = text(root + ".permission").strip();
            if (!permission.matches("[a-z0-9_.+:-]{1,160}") || !ids.add(role))
                throw new IllegalArgumentException("Invalid or duplicate Discord role mapping");
            result.add(new RoleMapping(permission, role));
        }
        return List.copyOf(result);
    }
    int roleSyncInterval() { return yaml.getInt("role-sync.interval-seconds", 60); }
    int auctionPageSize() { return yaml.getInt("auction-page-size", number("page-size")); }
    record RoleMapping(String permission, String role) {}
    public String text(String path) { return yaml.getString(path, ""); }
    String text(String path, String fallback) { return yaml.getString(path, fallback); }
    boolean contains(String path) { return yaml.contains(path); }
    int statusColour(String state) {
        String path = "status." + state + ".colour";
        if (yaml.contains(path)) return colour(path);
        return switch (state) {
            case "maintenance" -> 0x3498DB;
            case "restarting" -> 0xFFF000;
            case "stopping" -> 0xFF5555;
            default -> 0x80FF00;
        };
    }
    public int number(String path) { return yaml.getInt(path); }
    public boolean bool(String path) { return yaml.getBoolean(path, false); }
    boolean feature(String name) { return yaml.getBoolean("features." + name, true); }
    public Set<String> keys(String path) {
        ConfigurationSection section = yaml.getConfigurationSection(path);
        return section == null ? Set.of() : Collections.unmodifiableSet(new LinkedHashSet<>(section.getKeys(false)));
    }
    public int colour(String path) {
        String value = text(path);
        if (!value.matches("#[0-9A-Fa-f]{6}")) throw new IllegalArgumentException("Invalid Discord colour");
        return Integer.parseInt(value.substring(1), 16);
    }
    private void bounded(String path, int min, int max) {
        if (!yaml.isInt(path) || number(path) < min || number(path) > max) throw new IllegalArgumentException("Invalid Discord limit: " + path);
    }
}
