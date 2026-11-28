package com.shotzok.core;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Server;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerLoginEvent;
import org.bukkit.event.server.ServerListPingEvent;

public final class ShotzokMaintenancePlugin implements Listener {
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();

    private final ShotzokCorePlugin plugin;
    private final OwnerConfigLoader configLoader;
    private YamlConfiguration config;

    public ShotzokMaintenancePlugin(ShotzokCorePlugin plugin) {
        this.plugin = plugin;
        this.configLoader = new OwnerConfigLoader(
                plugin,
                OwnerConfigProfile.MAINTENANCE);
    }

    public void onDisable() {
        // Nothing to clean up yet; kept so ShotzokCorePlugin can disable every module uniformly.
    }

    public void onEnable() {
        initializeConfig();
        getServer().getPluginManager().registerEvents(this, plugin);
    }

    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("shotzokcore.maintenance.admin")) {
            message(sender, "no-permission");
            return true;
        }
        if (args.length == 0 || args[0].equalsIgnoreCase("status")) {
            message(sender, enabled() ? "status-on" : "status-off");
            return true;
        }
        if (args[0].equalsIgnoreCase("on")) {
            setEnabled(sender, true);
            return true;
        }
        if (args[0].equalsIgnoreCase("off")) {
            setEnabled(sender, false);
            return true;
        }
        if (args[0].equalsIgnoreCase("reload")) {
            if (!reloadConfigSafely()) {
                return true;
            }
            message(sender, "reloaded");
            return true;
        }
        if (args[0].equalsIgnoreCase("add") && args.length >= 2) {
            addAllowed(sender, args[1]);
            return true;
        }
        if (args[0].equalsIgnoreCase("remove") && args.length >= 2) {
            removeAllowed(sender, args[1]);
            return true;
        }
        if (args[0].equalsIgnoreCase("list")) {
            listAllowed(sender);
            return true;
        }
        message(sender, "usage");
        return true;
    }

    public List<String> onTabComplete(CommandSender sender, String[] args) {
        if (!sender.hasPermission("shotzokcore.maintenance.admin")) {
            return List.of();
        }
        if (args.length == 1) {
            return startsWith(args[0], List.of("on", "off", "status", "reload", "add", "remove", "list"));
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("remove")) {
            return startsWith(args[1], allowedDisplayNames());
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("add")) {
            return getServer().getOnlinePlayers().stream()
                    .map(Player::getName)
                    .filter(name -> name.toLowerCase(Locale.ROOT).startsWith(args[1].toLowerCase(Locale.ROOT)))
                    .toList();
        }
        return List.of();
    }

    @EventHandler
    public void onLogin(PlayerLoginEvent event) {
        if (!enabled() || canBypass(event.getPlayer())) {
            return;
        }
        event.disallow(PlayerLoginEvent.Result.KICK_OTHER, multiLine("messages.join-denied"));
    }

    @EventHandler
    public void onServerListPing(ServerListPingEvent event) {
        if (!enabled() || !config.getBoolean("motd.enabled", true)) {
            return;
        }
        event.motd(legacy(config.getString("motd.line-1", "&b&lShotSurvival") + "\n" + config.getString("motd.line-2", "&cmaintenance")));
    }

    private void setEnabled(CommandSender sender, boolean enabled) {
        boolean current = enabled();
        if (current == enabled) {
            message(sender, enabled ? "already-enabled" : "already-disabled");
            return;
        }
        if (!updateConfig(
                List.of("enabled"),
                candidate -> candidate.set("enabled", enabled))) {
            message(sender, "save-failed");
            return;
        }
        plugin.discordStatusChanged();
        message(sender, enabled ? "enabled" : "disabled");
        broadcast(enabled ? "broadcast-enabled" : "broadcast-disabled");
        if (enabled) {
            kickNonBypassPlayers();
        }
    }

    private void addAllowed(CommandSender sender, String playerName) {
        Player player = getServer().getPlayerExact(playerName);
        if (player == null) {
            message(sender, "player-not-online");
            return;
        }
        UUID uuid = player.getUniqueId();
        String uuidString = uuid.toString();
        String name = player.getName();
        List<String> allowed = new ArrayList<>(config.getStringList("allowed-players"));
        if (containsIgnoreCase(allowed, uuidString)) {
            message(sender, "already-added", Map.of("player", name));
            return;
        }
        allowed.add(uuidString);
        if (!updateConfig(
                List.of("allowed-players", "allowed-player-names"),
                candidate -> {
                    candidate.set("allowed-players", allowed);
                    candidate.set(
                            "allowed-player-names." + uuidString,
                            name);
                })) {
            message(sender, "save-failed");
            return;
        }
        message(sender, "added", Map.of("player", name));
    }

    private void removeAllowed(CommandSender sender, String playerName) {
        List<String> allowed = new ArrayList<>(config.getStringList("allowed-players"));
        String target = removeTarget(playerName);
        boolean removed = allowed.removeIf(value -> value.equalsIgnoreCase(target) || value.equalsIgnoreCase(playerName));
        if (!removed) {
            message(sender, "not-found");
            return;
        }
        if (!updateConfig(
                List.of("allowed-players", "allowed-player-names"),
                candidate -> {
                    candidate.set("allowed-players", allowed);
                    candidate.set(
                            "allowed-player-names." + target,
                            null);
                })) {
            message(sender, "save-failed");
            return;
        }
        message(sender, "removed", Map.of("player", playerName));
    }

    private void listAllowed(CommandSender sender) {
        List<String> allowed = allowedDisplayNames();
        if (allowed.isEmpty()) {
            message(sender, "list-empty");
            return;
        }
        message(sender, "list-header", Map.of("players", String.join(", ", allowed)));
    }

    private void kickNonBypassPlayers() {
        Component message = multiLine("messages.kick");
        for (Player player : getServer().getOnlinePlayers()) {
            if (!canBypass(player)) {
                player.kick(message);
            }
        }
    }

    private boolean canBypass(Player player) {
        if (player.hasPermission("shotzokcore.maintenance.bypass")) {
            return true;
        }
        if (config.getBoolean("bypass-op", true) && player.isOp()) {
            return true;
        }
        List<String> allowed = config.getStringList("allowed-players");
        return containsIgnoreCase(allowed, player.getUniqueId().toString());
    }

    public boolean enabled() {
        return config != null && config.getBoolean("enabled", false);
    }

    private void broadcast(String key) {
        String raw = config.getString("messages." + key, "");
        if (raw == null || raw.isBlank()) {
            return;
        }
        getServer().broadcast(legacy(config.getString("messages.prefix", "") + raw));
    }

    private void message(CommandSender sender, String key) {
        message(sender, key, Map.of());
    }

    private void message(CommandSender sender, String key, Map<String, String> replacements) {
        String raw = config.getString("messages." + key, key);
        if (raw == null || raw.isBlank()) {
            return;
        }
        sender.sendMessage(legacy(config.getString("messages.prefix", "") + replace(raw, replacements)));
    }

    private Component multiLine(String path) {
        List<String> lines = config.getStringList(path);
        if (lines.isEmpty()) {
            return legacy(config.getString(path, ""));
        }
        return legacy(String.join("\n", lines.stream().filter(line -> line != null && !line.isBlank()).toList()));
    }

    private List<String> startsWith(String prefix, List<String> values) {
        String lower = prefix.toLowerCase(Locale.ROOT);
        return values.stream()
                .filter(value -> value.toLowerCase(Locale.ROOT).startsWith(lower))
                .toList();
    }

    private boolean containsIgnoreCase(List<String> values, String value) {
        return values.stream().anyMatch(entry -> entry.equalsIgnoreCase(value));
    }

    private String replace(String input, Map<String, String> replacements) {
        String output = input == null ? "" : input;
        for (Map.Entry<String, String> entry : replacements.entrySet()) {
            output = output.replace("%" + entry.getKey() + "%", entry.getValue());
        }
        return output;
    }

    private Component legacy(String input) {
        return LEGACY.deserialize(input == null ? "" : input).decoration(TextDecoration.ITALIC, false);
    }

    private boolean updateConfig(
            Collection<String> sections,
            OwnerConfigLoader.ConfigMutation mutation
    ) {
        try {
            this.config = configLoader.updateTopLevelSectionsValidated(
                    sections,
                    mutation,
                    StaffSecurityConfigValidation::maintenance);
            return true;
        } catch (IOException exception) {
            getLogger().warning("Could not save maintenance.yml: " + exception.getMessage());
            return false;
        }
    }

    private void initializeConfig() {
        try {
            this.config = configLoader.loadInitialValidated(
                    StaffSecurityConfigValidation::maintenance);
            logConfigMutation();
        } catch (IOException exception) {
            getLogger().severe(
                    "Could not initialize maintenance.yml: "
                            + exception.getMessage());
            throw new IllegalStateException(
                    "Could not initialize maintenance.yml.",
                    exception);
        }
    }

    private boolean reloadConfigSafely() {
        OwnerConfigLoader.ReloadResult<YamlConfiguration> result =
                configLoader.reloadValidated(
                        StaffSecurityConfigValidation::maintenance);
        if (!result.accepted()) {
            return false;
        }
        this.config = result.value();
        logConfigMutation();
        plugin.discordStatusChanged();
        return true;
    }

    private void logConfigMutation() {
        if (configLoader.lastLoadMutated()) {
            getLogger().info(
                    "Updated maintenance.yml with missing default options.");
        }
    }

    private List<String> allowedDisplayNames() {
        Set<String> names = new LinkedHashSet<>();
        ConfigurationSection section = config.getConfigurationSection("allowed-player-names");
        for (String value : config.getStringList("allowed-players")) {
            String display = section == null ? null : section.getString(value);
            names.add(display == null || display.isBlank() ? value : display);
        }
        return List.copyOf(names);
    }

    private String removeTarget(String input) {
        Player online = getServer().getPlayerExact(input);
        if (online != null) {
            return online.getUniqueId().toString();
        }
        if (isUuid(input)) {
            return input;
        }
        ConfigurationSection section = config.getConfigurationSection("allowed-player-names");
        if (section != null) {
            for (String uuid : section.getKeys(false)) {
                if (input.equalsIgnoreCase(section.getString(uuid, ""))) {
                    return uuid;
                }
            }
        }
        return input;
    }

    private boolean isUuid(String input) {
        try {
            UUID.fromString(input);
            return true;
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    private Server getServer() {
        return plugin.getServer();
    }

    private Logger getLogger() {
        return plugin.getLogger();
    }
}
