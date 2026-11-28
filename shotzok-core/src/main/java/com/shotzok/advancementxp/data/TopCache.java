package com.shotzok.advancementxp.data;

import com.shotzok.advancementxp.service.LevelService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Immutable, periodically refreshed snapshot of the level leaderboard so hot paths
 * (PlaceholderAPI, menus, commands) never scan player files on the main thread.
 */
public final class TopCache {
    private final PlayerDataService playerDataService;
    private final LevelService levelService;
    private final AtomicBoolean dirty = new AtomicBoolean(true);
    private volatile List<PlayerData> sorted = List.of();

    public TopCache(PlayerDataService playerDataService, LevelService levelService) {
        this.playerDataService = playerDataService;
        this.levelService = levelService;
    }

    public void markDirty() {
        dirty.set(true);
    }

    public void refreshIfDirty() {
        if (dirty.compareAndSet(true, false)) {
            refresh();
        }
    }

    public List<PlayerData> sorted() {
        return sorted;
    }

    public List<PlayerData> top(int limit) {
        List<PlayerData> snapshot = sorted;
        return snapshot.subList(0, Math.max(0, Math.min(limit, snapshot.size())));
    }

    public int position(UUID uuid) {
        List<PlayerData> snapshot = sorted;
        for (int index = 0; index < snapshot.size(); index++) {
            if (snapshot.get(index).uuid().equals(uuid)) {
                return index + 1;
            }
        }
        return snapshot.size() + 1;
    }

    private void refresh() {
        List<PlayerData> all = playerDataService.allKnown();
        // Scores are captured up front: sorting live objects whose XP changes mid-sort
        // can violate the comparator contract and throw.
        List<Map.Entry<PlayerData, Long>> scored = new ArrayList<>(all.size());
        for (PlayerData data : all) {
            PlayerData snapshot = new PlayerData(
                    data.uuid(),
                    data.name(),
                    data.level(),
                    data.xp(),
                    data.rebirths(),
                    data.rewardedAdvancements(),
                    data.claimedRewards());
            scored.add(Map.entry(snapshot, levelService.totalXp(snapshot)));
        }
        scored.sort(java.util.Comparator
                .<Map.Entry<PlayerData, Long>>comparingInt(entry -> entry.getKey().rebirths()).reversed()
                .thenComparing(Map.Entry.<PlayerData, Long>comparingByValue().reversed()));
        List<PlayerData> result = new ArrayList<>(scored.size());
        for (Map.Entry<PlayerData, Long> entry : scored) {
            result.add(entry.getKey());
        }
        this.sorted = List.copyOf(result);
    }
}
