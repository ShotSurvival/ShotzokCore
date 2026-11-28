package com.shotzok.advancementxp.reward;

import com.shotzok.advancementxp.config.PluginConfig;
import com.shotzok.advancementxp.config.RewardDefinition;
import com.shotzok.advancementxp.data.PlayerData;
import com.shotzok.advancementxp.data.PlayerDataService;
import com.shotzok.advancementxp.text.Messages;
import com.shotzok.core.ShotzokCorePlugin;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

public final class RewardService {
    private static final Pattern LEGACY_KEY_COMMAND = Pattern.compile(
            "(?i)^keys\\s+give\\s+%player%\\s+([0-9]+(?:\\.[0-9]+)?)\\s*$");
    private final JavaPlugin plugin;
    private final Messages messages;
    private final PlayerDataService playerDataService;
    private PluginConfig config;

    public RewardService(JavaPlugin plugin, PluginConfig config, Messages messages, PlayerDataService playerDataService) {
        this.plugin = plugin;
        this.config = config;
        this.messages = messages;
        this.playerDataService = playerDataService;
    }

    public void setConfig(PluginConfig config) {
        this.config = config;
    }

    public ClaimResult claim(Player player, int level) {
        PlayerData data = playerDataService.get(player);
        if (level < 1 || level > config.maxLevel()) {
            messages.send(player, "invalid-level", Map.of("max_level", String.valueOf(config.maxLevel())));
            return ClaimResult.NO_REWARD;
        }
        if (!LevelRewardPolicy.isUnlocked(data.level(), level, config.maxLevel())) {
            messages.send(player, "reward-locked", Map.of("level", String.valueOf(level)));
            return ClaimResult.LOCKED;
        }
        if (data.claimedRewards().contains(level)) {
            messages.send(player, "reward-already-claimed", Map.of("level", String.valueOf(level)));
            return ClaimResult.ALREADY_CLAIMED;
        }
        if (!config.hasReward(level)) {
            messages.send(player, "reward-not-configured", Map.of("level", String.valueOf(level)));
            return ClaimResult.NO_REWARD;
        }

        RewardDefinition reward = config.rewardForLevel(level);
        double keyAmount = keyAmount(reward);
        if (keyAmount < 0D) {
            messages.send(player, "reward-economy-unavailable");
            return ClaimResult.NO_REWARD;
        }
        data.claimedRewards().add(level);
        if (!playerDataService.saveAndWait(data)) {
            data.claimedRewards().remove(level);
            messages.send(player, "reward-economy-unavailable");
            return ClaimResult.NO_REWARD;
        }
        if (!awardKeys(player, keyAmount)) {
            data.claimedRewards().remove(level);
            if (!playerDataService.saveAndWait(data)) {
                plugin.getLogger().severe("Could not roll back persisted level " + level
                        + " claim after its economy award failed for " + player.getUniqueId() + ".");
            }
            messages.send(player, "reward-economy-unavailable");
            return ClaimResult.NO_REWARD;
        }
        dispatchNonKeyCommands(player, level, reward);
        messages.send(player, "reward-claimed", Map.of(
                "level", String.valueOf(level),
                "reward", reward.display()
        ));
        plugin.getLogger().info(player.getName() + " claimed AdvancementXP level " + level + " reward.");
        return ClaimResult.CLAIMED;
    }

    public int claimAll(Player player) {
        PlayerData data = playerDataService.get(player);
        List<Integer> levels = new ArrayList<>();
        for (int level = 1; level <= config.maxLevel(); level++) {
            if (LevelRewardPolicy.isUnlocked(data.level(), level, config.maxLevel())
                    && !data.claimedRewards().contains(level)
                    && config.hasReward(level)) {
                levels.add(level);
            }
        }
        if (levels.isEmpty()) {
            messages.send(player, "reward-claim-all-none");
            return 0;
        }

        double totalKeys = 0D;
        for (int level : levels) {
            double amount = keyAmount(config.rewardForLevel(level));
            if (amount < 0D) {
                messages.send(player, "reward-economy-unavailable");
                return 0;
            }
            totalKeys += amount;
        }
        data.claimedRewards().addAll(levels);
        if (!playerDataService.saveAndWait(data)) {
            data.claimedRewards().removeAll(levels);
            messages.send(player, "reward-economy-unavailable");
            return 0;
        }
        if (!awardKeys(player, totalKeys)) {
            data.claimedRewards().removeAll(levels);
            if (!playerDataService.saveAndWait(data)) {
                plugin.getLogger().severe("Could not roll back persisted claim-all after its economy award failed for "
                        + player.getUniqueId() + ": " + levels);
            }
            messages.send(player, "reward-economy-unavailable");
            return 0;
        }

        for (int level : levels) {
            RewardDefinition reward = config.rewardForLevel(level);
            dispatchNonKeyCommands(player, level, reward);
        }

        messages.send(player, "reward-claim-all", Map.of("amount", String.valueOf(levels.size())));
        plugin.getLogger().info(player.getName() + " claimed " + levels.size() + " AdvancementXP rewards with claim all: " + levels);
        return levels.size();
    }

    private double keyAmount(RewardDefinition reward) {
        double total = 0D;
        for (String command : reward.commands()) {
            Matcher matcher = LEGACY_KEY_COMMAND.matcher(command.trim());
            if (!matcher.matches()) {
                continue;
            }
            double amount;
            try {
                amount = Double.parseDouble(matcher.group(1));
            } catch (NumberFormatException exception) {
                return -1D;
            }
            total += amount;
        }
        return total;
    }

    private boolean awardKeys(Player player, double amount) {
        return amount <= 0D || plugin instanceof ShotzokCorePlugin core
                && core.depositKeys(player, core.keyCurrency(), amount);
    }

    private void dispatchNonKeyCommands(Player player, int level, RewardDefinition reward) {
        for (String command : reward.commands()) {
            if (LEGACY_KEY_COMMAND.matcher(command.trim()).matches()) {
                continue;
            }
            String parsed = command
                    .replace("%player%", player.getName())
                    .replace("%uuid%", player.getUniqueId().toString())
                    .replace("%level%", String.valueOf(level));
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), parsed);
        }
    }
}
