package com.shotzok.advancementxp.service;

import com.shotzok.advancementxp.config.PluginConfig;
import com.shotzok.advancementxp.data.PlayerData;
import com.shotzok.advancementxp.data.PlayerDataService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import org.bukkit.entity.Player;

public final class RebirthService {
    public enum XpSource {
        ADVANCEMENT("advancements"),
        DAILY_QUEST("daily-quests"),
        CHALLENGE("challenges");

        private final String configKey;

        XpSource(String configKey) {
            this.configKey = configKey;
        }
    }

    public enum RebirthResult {
        SUCCESS,
        DISABLED,
        NOT_READY,
        MAX_REBIRTHS,
        SAVE_FAILED
    }

    private final PlayerDataService playerDataService;
    private PluginConfig config;

    public RebirthService(PluginConfig config, PlayerDataService playerDataService) {
        this.config = config;
        this.playerDataService = playerDataService;
    }

    public void setConfig(PluginConfig config) {
        this.config = config;
    }

    public boolean enabled() {
        return config.bool("rebirth.enabled", true);
    }

    public int requiredLevel() {
        return Math.min(config.maxLevel(), Math.max(1, config.integer("rebirth.required-level", config.maxLevel())));
    }

    public int maximumRebirths() {
        return config.integer("rebirth.maximum-rebirths", -1);
    }

    public boolean canRebirth(PlayerData data) {
        int maximum = maximumRebirths();
        return enabled() && data.level() >= requiredLevel() && (maximum < 0 || data.rebirths() < maximum);
    }

    public double xpMultiplier(PlayerData data) {
        return multiplier(data.rebirths(), "rebirth.xp-multiplier");
    }

    public long effectiveXp(PlayerData data, long baseXp, XpSource source) {
        if (baseXp <= 0L) {
            return 0L;
        }
        double multiplier = sourceEnabled("rebirth.xp-multiplier", source.configKey) ? xpMultiplier(data) : 1D;
        BigDecimal adjusted = BigDecimal.valueOf(baseXp).multiply(BigDecimal.valueOf(multiplier));
        BigDecimal maximum = BigDecimal.valueOf(Long.MAX_VALUE);
        return adjusted.compareTo(maximum) >= 0 ? Long.MAX_VALUE : adjusted.setScale(0, RoundingMode.FLOOR).longValue();
    }

    public long effectiveXp(Player player, long baseXp, XpSource source) {
        return effectiveXp(playerDataService.get(player), baseXp, source);
    }

    public RebirthResult rebirth(Player player) {
        PlayerData data = playerDataService.get(player);
        if (!enabled()) {
            return RebirthResult.DISABLED;
        }
        if (data.level() < requiredLevel()) {
            return RebirthResult.NOT_READY;
        }
        int maximum = maximumRebirths();
        if (maximum >= 0 && data.rebirths() >= maximum) {
            return RebirthResult.MAX_REBIRTHS;
        }
        int previousLevel = data.level();
        long previousXp = data.xp();
        int previousRebirths = data.rebirths();
        java.util.Set<Integer> previousClaims = new java.util.HashSet<>(data.claimedRewards());

        data.setLevel(1);
        data.setXp(0L);
        data.setRebirths(previousRebirths == Integer.MAX_VALUE ? Integer.MAX_VALUE : previousRebirths + 1);
        data.claimedRewards().clear();
        if (playerDataService.saveAndWait(data)) {
            return RebirthResult.SUCCESS;
        }

        data.setLevel(previousLevel);
        data.setXp(previousXp);
        data.setRebirths(previousRebirths);
        data.claimedRewards().addAll(previousClaims);
        playerDataService.saveAndWait(data);
        return RebirthResult.SAVE_FAILED;
    }

    public String formatMultiplier(double multiplier) {
        return BigDecimal.valueOf(multiplier).stripTrailingZeros().toPlainString();
    }

    private double multiplier(int rebirths, String path) {
        if (!enabled()) {
            return 1D;
        }
        double base = config.decimal(path + ".base", 1D);
        double perRebirth = config.decimal(path + ".per-rebirth", 0.1D);
        double value = base + perRebirth * rebirths;
        double maximum = config.decimal(path + ".maximum", -1D);
        if (maximum >= 0D) {
            value = Math.min(value, maximum);
        }
        return Math.max(0D, value);
    }

    private boolean sourceEnabled(String path, String source) {
        return enabled() && config.bool(path + ".sources." + source, true);
    }
}
