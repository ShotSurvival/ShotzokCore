package com.shotzok.settings;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

public final class SettingsController {
    private final ShotzokSettingsPlugin plugin;
    private final SettingsService settingsService;

    public SettingsController(ShotzokSettingsPlugin plugin, SettingsService settingsService) {
        this.plugin = plugin;
        this.settingsService = settingsService;
    }

    public PlayerSettings settings(Player player) {
        return settingsService.get(player);
    }

    public boolean toggle(Player player, String key) {
        return toggle(player, key, true);
    }

    boolean toggle(Player player, String key, boolean sendFeedback) {
        PlayerSettings previous = settingsService.get(player);
        if (!unlocked(player, key)) {
            sendLockedMessage(player, key);
            return SettingsKeys.value(previous, key);
        }
        var funding = com.shotzok.economy.bank.FundingPreferences.kind(key);
        if (funding != null) {
            try { com.shotzok.economy.bank.FundingPreferences.cycle(player, funding); }
            catch (RuntimeException failure) {
                player.sendMessage(Text.legacy(plugin.getConfig().getString("messages.save-failed", "")));
            }
            return true;
        }
        PlayerSettings updated = SettingsKeys.toggled(previous, key);
        if (previous.equals(updated)) {
            return SettingsKeys.value(updated, key);
        }

        settingsService.set(player.getUniqueId(), updated).thenAccept(saved -> {
            if (saved) {
                return;
            }
            Bukkit.getScheduler().runTask(plugin.bukkitPlugin(), () -> {
                if (!player.isOnline()) {
                    return;
                }
                String prefix = plugin.getConfig().getString(
                        "messages.prefix", "&8[&6Settings&8] ");
                String message = plugin.getConfig().getString(
                        "messages.save-failed",
                        "&cThat setting could not be saved; its previous value remains active.");
                player.sendMessage(Text.legacy(prefix + message));
                SettingsEffects.apply(player, settingsService.get(player));
            });
        });
        if (previous.scoreboard() != updated.scoreboard()) {
            applyScoreboardVisibility(player, updated.scoreboard());
        }
        if (previous.nightVision() != updated.nightVision()) {
            SettingsEffects.applyNightVision(player, updated.nightVision());
        }
        if (previous.mobTargeting() != updated.mobTargeting()
                || previous.phantomTargeting() != updated.phantomTargeting()) {
            SettingsEffects.clearBlockedMobTargets(player, updated);
        }
        if (sendFeedback) {
            sendToggleMessage(player, key, SettingsKeys.value(updated, key));
        }
        return SettingsKeys.value(updated, key);
    }

    public String label(String key) {
        return plugin.getConfig().getString("settings." + key + ".label", key);
    }

    public String state(boolean enabled) {
        return enabled
                ? plugin.getConfig().getString("dialog.state-on", "&aON")
                : plugin.getConfig().getString("dialog.state-off", "&cOFF");
    }

    public String state(Player player, String key, boolean enabled) {
        var funding = com.shotzok.economy.bank.FundingPreferences.kind(key);
        if (funding != null && unlocked(player, key)) {
            String mode = com.shotzok.economy.bank.FundingPreferences.get(player, funding).name().toLowerCase(java.util.Locale.ROOT);
            return plugin.getConfig().getString("funding-labels." + mode, switch (mode) {
                case "cash" -> "Cash only";
                case "both" -> "Cash, then bank";
                default -> "Bank only";
            });
        }
        return unlocked(player, key)
                ? state(enabled)
                : plugin.getConfig().getString("dialog.state-locked", "&cLOCKED");
    }

    public boolean unlocked(Player player, String key) {
        if (!plugin.getConfig().getBoolean("settings." + key + ".enabled", true)) {
            return false;
        }
        String permission = plugin.getConfig().getString("settings." + key + ".permission", "");
        return permission == null || permission.isBlank() || player.hasPermission(permission);
    }

    public boolean supports(String key) {
        return SettingsKeys.ordered().contains(key) || com.shotzok.economy.bank.FundingPreferences.kind(key) != null;
    }

    public void applyScoreboardVisibility(Player player, boolean visible) {
        String path = visible ? "settings.scoreboard.on-commands" : "settings.scoreboard.off-commands";
        if (!plugin.getConfig().getStringList(path).isEmpty()) {
            applyCommands(player, path);
            return;
        }
        if (Bukkit.getPluginManager().isPluginEnabled("TAB")) {
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "tab scoreboard " + (visible ? "on " : "off ") + player.getName() + " -s");
        }
    }

    private void sendToggleMessage(Player player, String key, boolean enabled) {
        String prefix = plugin.getConfig().getString("messages.prefix", "&8[&6Settings&8] ");
        String rawMessage = plugin.getConfig().getString("messages.toggled", "&a%label% is now %state%&a.");
        if (rawMessage == null || rawMessage.isBlank()) {
            return;
        }
        String message = rawMessage
                .replace("%label%", label(key))
                .replace("%state%", state(enabled));
        if ((prefix + message).isBlank()) {
            return;
        }
        player.sendMessage(Text.legacy(prefix + message));
    }

    private void sendLockedMessage(Player player, String key) {
        String prefix = plugin.getConfig().getString("messages.prefix", "&8[&6Settings&8] ");
        String raw = plugin.getConfig().getString("messages.locked", "&c%label% is locked. A rank is required.");
        if (raw != null && !raw.isBlank()) {
            player.sendMessage(Text.legacy(prefix + raw.replace("%label%", label(key))));
        }
    }

    private void applyCommands(Player player, String path) {
        for (String command : plugin.getConfig().getStringList(path)) {
            String cleaned = command.trim();
            if (!cleaned.isEmpty()) {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cleaned.replace("%player%", player.getName()));
            }
        }
    }
}
