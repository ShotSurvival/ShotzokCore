package com.shotzok.advancementxp.service;

import com.shotzok.advancementxp.config.PluginConfig;
import com.shotzok.advancementxp.data.PlayerData;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public final class LevelService {
    private PluginConfig config;

    public LevelService(PluginConfig config) {
        this.config = config;
    }

    public void setConfig(PluginConfig config) {
        this.config = config;
    }

    public LevelChangeResult addXp(PlayerData data, long amount) {
        long safeAmount = Math.max(0L, amount);
        data.setXp(saturatingAdd(data.xp(), safeAmount));
        List<Integer> gained = new ArrayList<>();
        while (data.level() < config.maxLevel()) {
            long needed = xpForNextLevel(data.level());
            if (data.xp() < needed) {
                break;
            }
            data.setXp(data.xp() - needed);
            data.setLevel(data.level() + 1);
            gained.add(data.level());
        }
        return new LevelChangeResult(safeAmount, gained);
    }

    private long saturatingAdd(long current, long amount) {
        if (Long.MAX_VALUE - current < amount) {
            return Long.MAX_VALUE;
        }
        return current + amount;
    }

    public void removeXp(PlayerData data, long amount) {
        long remaining = Math.max(0L, amount);
        while (remaining > 0 && (data.xp() > 0 || data.level() > 1)) {
            if (data.xp() >= remaining) {
                data.setXp(data.xp() - remaining);
                return;
            }
            remaining -= data.xp();
            if (data.level() <= 1) {
                data.setXp(0L);
                return;
            }
            data.setLevel(data.level() - 1);
            data.setXp(xpForNextLevel(data.level()));
        }
        if (data.level() <= 1) {
            data.setLevel(1);
            data.setXp(0L);
        }
    }

    public long xpForNextLevel(int level) {
        return config.xpForNextLevel(level);
    }

    public long totalXp(PlayerData data) {
        long total = 0L;
        for (int level = 1; level < data.level(); level++) {
            total = saturatingAdd(total, xpForNextLevel(level));
        }
        return saturatingAdd(total, data.xp());
    }

    public long remainingXp(PlayerData data) {
        if (data.level() >= config.maxLevel()) {
            return 0L;
        }
        return Math.max(0L, xpForNextLevel(data.level()) - data.xp());
    }

    public int progressPercent(PlayerData data) {
        if (data.level() >= config.maxLevel()) {
            return 100;
        }
        long next = xpForNextLevel(data.level());
        if (next <= 0) {
            return 100;
        }
        return (int) Math.max(0, Math.min(100, Math.round((data.xp() * 100D) / next)));
    }

    public String progressBar(PlayerData data) {
        int length = Math.max(1, config.integer("progress-bar.length", 20));
        int filled = (int) Math.round((progressPercent(data) / 100D) * length);
        String filledSymbol = config.string("progress-bar.filled", "&a|");
        String emptySymbol = config.string("progress-bar.empty", "&7|");
        return filledSymbol.repeat(Math.max(0, filled)) + emptySymbol.repeat(Math.max(0, length - filled));
    }

    public List<PlayerData> sortTop(List<PlayerData> data, int limit) {
        return data.stream()
                .sorted(Comparator.comparingLong(this::totalXp).reversed())
                .limit(Math.max(1, limit))
                .toList();
    }
}
