package com.shotzok.keyshop;

import com.shotzok.settings.ScoreboardValueFormatter;
import com.shotzok.settings.SettingsKeys;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;
import org.bukkit.Statistic;
import org.bukkit.entity.Player;

public final class KeyShopExpansion extends PlaceholderExpansion {
    private final ShotzokKeyShopPlugin plugin;
    private final KeyShopService service;

    public KeyShopExpansion(ShotzokKeyShopPlugin plugin, KeyShopService service) {
        this.plugin = plugin;
        this.service = service;
    }

    @Override
    public String getIdentifier() {
        return "shotzokcore";
    }

    @Override
    public String getAuthor() {
        return "Shotzok";
    }

    @Override
    public String getVersion() {
        return plugin.bukkitPlugin().getPluginMeta().getVersion();
    }

    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public String onRequest(OfflinePlayer offlinePlayer, String params) {
        if (!(offlinePlayer instanceof Player player)) {
            return params.equalsIgnoreCase("chat_name") && offlinePlayer != null && offlinePlayer.getName() != null ? offlinePlayer.getName() : "";
        }

        String tagColor = service.activeTagColor(player);
        String suffix = service.activeSuffix(player);
        String coloredSuffix = service.coloredSuffix(tagColor, suffix);
        return switch (params.toLowerCase()) {
            case "name_color", "tag_color" -> tagColor;
            case "suffix", "colored_suffix", "tag" -> coloredSuffix;
            case "raw_suffix", "raw_tag" -> suffix;
            case "chat_name" -> player.getName() + coloredSuffix;
            case "scoreboard_keys_line" -> plugin.bukkitPlugin().scoreboardLine(player, SettingsKeys.SCOREBOARD_KEYS,
                    ScoreboardValueFormatter.compactNumber(service.balance(player)));
            case "scoreboard_money_line" -> plugin.bukkitPlugin().scoreboardMoneyLine(player);
            case "scoreboard_rebirth_line", "scoreboard_level_line" -> "";
            case "scoreboard_playtime_line" -> plugin.bukkitPlugin().scoreboardLine(player, SettingsKeys.SCOREBOARD_PLAYTIME,
                    ScoreboardValueFormatter.playtime(player.getStatistic(Statistic.PLAY_ONE_MINUTE)));
            case "scoreboard_ping_line" -> plugin.bukkitPlugin().scoreboardLine(player, SettingsKeys.SCOREBOARD_PING,
                    String.valueOf(Math.max(0, player.getPing())));
            case "scoreboard_kills_line" -> plugin.bukkitPlugin().scoreboardLine(player, SettingsKeys.SCOREBOARD_KILLS,
                    String.valueOf(Math.max(0, player.getStatistic(Statistic.PLAYER_KILLS))));
            case "scoreboard_deaths_line" -> plugin.bukkitPlugin().scoreboardLine(player, SettingsKeys.SCOREBOARD_DEATHS,
                    String.valueOf(Math.max(0, player.getStatistic(Statistic.DEATHS))));
            case "scoreboard_challenge_line" -> plugin.bukkitPlugin().pinnedChallengeScoreboardLine(player);
            default -> null;
        };
    }

}
