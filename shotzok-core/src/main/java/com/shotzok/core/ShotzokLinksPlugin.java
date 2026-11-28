package com.shotzok.core;

import com.shotzok.core.sound.ConfiguredSoundAdapter;
import com.shotzok.core.text.ConfigText;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

public final class ShotzokLinksPlugin {
    private final ShotzokCorePlugin plugin;
    private final OwnerConfigLoader configLoader;
    private YamlConfiguration config;

    public ShotzokLinksPlugin(ShotzokCorePlugin plugin) {
        this.plugin = plugin;
        this.configLoader = new OwnerConfigLoader(
                plugin,
                OwnerConfigProfile.LINKS);
    }

    public void onDisable() {
        // Nothing to clean up yet; kept so ShotzokCorePlugin can disable every module uniformly.
    }

    public void onEnable() {
        initializeConfig();
    }

    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
            if (!sender.hasPermission("shotzokcore.links.reload")) {
                message(sender, "no-permission", Map.of());
                return true;
            }
            if (!reloadConfigSafely()) {
                return true;
            }
            message(sender, "reloaded", Map.of());
            return true;
        }
        if (!(sender instanceof Player player)) {
            message(sender, "player-only", Map.of());
            return true;
        }
        String key = LinkCommand.key(command.getName());
        if (!player.hasPermission("shotzokcore.links." + key)) {
            message(player, "no-permission", Map.of());
            return true;
        }
        sendLink(player, key);
        return true;
    }

    public List<String> onTabComplete(CommandSender sender, String[] args) {
        if (args.length == 1 && sender.hasPermission("shotzokcore.links.reload") && "reload".startsWith(args[0].toLowerCase(java.util.Locale.ROOT))) {
            return List.of("reload");
        }
        return List.of();
    }

    private void sendLink(Player player, String key) {
        String path = "links." + key;
        String url = config.getString(path + ".url", "");
        Map<String, String> replacements = Map.of("url", url);
        for (String line : config.getStringList(path + ".chat")) {
            if (line == null || line.isBlank()) {
                continue;
            }
            Component component = safeText(
                    config.getString("messages.prefix", "") + line,
                    replacements)
                    .clickEvent(ClickEvent.openUrl(url))
                    .hoverEvent(HoverEvent.showText(safeText(
                            config.getString(path + ".hover", "&eClick to open %url%"),
                            replacements)));
            player.sendMessage(component);
        }
        String actionbar = config.getString(path + ".actionbar", "");
        if (!actionbar.isBlank()) {
            player.sendActionBar(safeText(actionbar, replacements));
        }
        play(player, path + ".sound");
    }

    private void play(Player player, String path) {
        try {
            ConfiguredSoundAdapter.read(config, path).play(player);
        } catch (IOException ignored) {
            // The active candidate was already validated; retain safe silence.
        }
    }

    private void message(CommandSender sender, String key, Map<String, String> replacements) {
        String raw = config.getString("messages." + key, key);
        if (raw == null || raw.isBlank()) {
            return;
        }
        sender.sendMessage(safeText(
                config.getString("messages.prefix", "") + raw,
                replacements));
    }

    static Component safeText(String input, Map<String, String> replacements) {
        return removeInteractiveEvents(ConfigText.parse(
                input == null ? "" : input,
                replacements));
    }

    private static Component removeInteractiveEvents(Component component) {
        return component
                .style(style -> style
                        .clickEvent(null)
                        .hoverEvent(null)
                        .insertion(null))
                .children(component.children().stream()
                        .map(ShotzokLinksPlugin::removeInteractiveEvents)
                        .toList());
    }

    private void initializeConfig() {
        try {
            this.config = configLoader.loadInitialValidated(
                    CommunicationConfigValidation::links);
            logConfigMutation();
        } catch (IOException exception) {
            getLogger().severe(
                    "Could not initialize links.yml: "
                            + exception.getMessage());
            throw new IllegalStateException(
                    "Could not initialize links.yml.",
                    exception);
        }
    }

    private boolean reloadConfigSafely() {
        OwnerConfigLoader.ReloadResult<YamlConfiguration> result =
                configLoader.reloadValidated(
                        CommunicationConfigValidation::links);
        if (!result.accepted()) {
            return false;
        }
        this.config = result.value();
        logConfigMutation();
        return true;
    }

    private void logConfigMutation() {
        if (configLoader.lastLoadMutated()) {
            getLogger().info("Updated links.yml with missing default options.");
        }
    }

    private Logger getLogger() {
        return plugin.getLogger();
    }
}
