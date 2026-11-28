package com.shotzok.advancementxp.placeholder;

import com.shotzok.advancementxp.AdvancementXpPlugin;
import com.shotzok.advancementxp.data.PlayerData;
import com.shotzok.advancementxp.data.PlayerDataService;
import com.shotzok.advancementxp.reward.LevelRewardPolicy;
import com.shotzok.advancementxp.data.TopCache;
import com.shotzok.advancementxp.service.LevelService;
import com.shotzok.advancementxp.service.RebirthService;
import com.shotzok.advancementxp.text.Text;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;

public final class AdvancementXpExpansion extends PlaceholderExpansion {
    private final AdvancementXpPlugin plugin;
    private final PlayerDataService playerDataService;
    private final LevelService levelService;
    private final RebirthService rebirthService;
    private final TopCache topCache;

    public AdvancementXpExpansion(AdvancementXpPlugin plugin, PlayerDataService playerDataService, LevelService levelService,
            RebirthService rebirthService, TopCache topCache) {
        this.plugin = plugin;
        this.playerDataService = playerDataService;
        this.levelService = levelService;
        this.rebirthService = rebirthService;
        this.topCache = topCache;
    }

    @Override
    public String getIdentifier() {
        return "advancementxp";
    }

    @Override
    public String getAuthor() {
        return "Shotzok";
    }

    @Override
    public String getVersion() {
        return plugin.version();
    }

    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public String onRequest(OfflinePlayer offlinePlayer, String params) {
        if (offlinePlayer == null || offlinePlayer.getUniqueId() == null) {
            return "";
        }
        String name = offlinePlayer.getName() == null ? "" : offlinePlayer.getName();
        PlayerData data;
        if (offlinePlayer instanceof Player player) {
            data = playerDataService.get(player);
        } else {
            data = playerDataService.get(offlinePlayer.getUniqueId(), name);
        }

        String normalized = params.toLowerCase();
        if (normalized.startsWith("top_")) {
            return topPlaceholder(normalized);
        }
        if (normalized.startsWith("reward_")) {
            return rewardPlaceholder(data, normalized);
        }

        return switch (normalized) {
            case "level" -> String.valueOf(data.level());
            case "xp" -> String.valueOf(data.xp());
            case "total_xp" -> String.valueOf(levelService.totalXp(data));
            case "next_xp" -> String.valueOf(levelService.xpForNextLevel(data.level()));
            case "remaining_xp" -> String.valueOf(levelService.remainingXp(data));
            case "progress_percent" -> String.valueOf(levelService.progressPercent(data));
            case "progress_bar" -> Text.legacy(levelService.progressBar(data));
            case "progress_fraction" -> data.xp() + "/" + levelService.xpForNextLevel(data.level());
            case "position" -> String.valueOf(position(data));
            case "rebirths" -> String.valueOf(data.rebirths());
            case "xp_multiplier" -> rebirthService.formatMultiplier(rebirthService.xpMultiplier(data));
            default -> null;
        };
    }

    private String rewardPlaceholder(PlayerData data, String params) {
        String[] parts = params.split("_", 3);
        if (parts.length != 3) {
            return null;
        }
        int level;
        try {
            level = Integer.parseInt(parts[1]);
        } catch (NumberFormatException exception) {
            return null;
        }
        if (level < 1 || level > plugin.pluginConfig().maxLevel()) {
            return null;
        }

        return switch (parts[2]) {
            case "display" -> Text.legacy(plugin.pluginConfig().rewardDisplay(level));
            case "state" -> rewardState(data, level);
            case "claimed" -> String.valueOf(data.claimedRewards().contains(level));
            default -> null;
        };
    }

    private String rewardState(PlayerData data, int level) {
        if (!LevelRewardPolicy.isUnlocked(data.level(), level, plugin.pluginConfig().maxLevel())) {
            return "locked";
        }
        if (data.claimedRewards().contains(level)) {
            return "claimed";
        }
        if (!plugin.pluginConfig().hasReward(level)) {
            return "no_reward";
        }
        return "unclaimed";
    }

    private String topPlaceholder(String params) {
        String[] parts = params.split("_", 3);
        if (parts.length != 3) {
            return null;
        }
        int position;
        try {
            position = Integer.parseInt(parts[1]);
        } catch (NumberFormatException exception) {
            return null;
        }
        if (position < 1) {
            return null;
        }

        java.util.List<PlayerData> top = topCache.top(position);
        if (top.size() < position) {
            return switch (parts[2]) {
                case "name" -> "None";
                case "level", "xp", "rebirths", "position" -> "0";
                default -> null;
            };
        }

        PlayerData data = top.get(position - 1);
        return switch (parts[2]) {
            case "name" -> data.name().isBlank() ? data.uuid().toString() : data.name();
            case "level" -> String.valueOf(data.level());
            case "xp" -> String.valueOf(levelService.totalXp(data));
            case "rebirths" -> String.valueOf(data.rebirths());
            case "position" -> String.valueOf(position);
            default -> null;
        };
    }

    private int position(PlayerData data) {
        return topCache.position(data.uuid());
    }
}
