package com.shotzok.advancementxp.api;

import com.shotzok.advancementxp.config.PluginConfig;
import com.shotzok.advancementxp.data.PlayerData;
import com.shotzok.advancementxp.data.PlayerDataService;
import com.shotzok.advancementxp.service.LevelService;
import com.shotzok.advancementxp.service.RebirthService;
import java.util.UUID;

public final class AdvancementXpApiImpl implements AdvancementXpApi {
    private final PlayerDataService playerDataService;
    private final LevelService levelService;
    private final RebirthService rebirthService;
    private PluginConfig config;

    public AdvancementXpApiImpl(PlayerDataService playerDataService, LevelService levelService, RebirthService rebirthService, PluginConfig config) {
        this.playerDataService = playerDataService;
        this.levelService = levelService;
        this.rebirthService = rebirthService;
        this.config = config;
    }

    public void setConfig(PluginConfig config) {
        this.config = config;
    }

    @Override
    public int getLevel(UUID uuid) {
        return data(uuid).level();
    }

    @Override
    public long getXp(UUID uuid) {
        return data(uuid).xp();
    }

    @Override
    public long getTotalXp(UUID uuid) {
        return levelService.totalXp(data(uuid));
    }

    @Override
    public long getXpForNextLevel(UUID uuid) {
        return levelService.xpForNextLevel(data(uuid).level());
    }

    @Override
    public long getRemainingXp(UUID uuid) {
        return levelService.remainingXp(data(uuid));
    }

    @Override
    public int getProgressPercent(UUID uuid) {
        return levelService.progressPercent(data(uuid));
    }

    @Override
    public int getRebirths(UUID uuid) {
        return data(uuid).rebirths();
    }

    @Override
    public double getXpMultiplier(UUID uuid) {
        return rebirthService.xpMultiplier(data(uuid));
    }

    private PlayerData data(UUID uuid) {
        return playerDataService.get(uuid, "");
    }
}
