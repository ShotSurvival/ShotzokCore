package com.shotzok.advancementxp.service;

import com.shotzok.advancementxp.config.PluginConfig;
import com.shotzok.advancementxp.data.PlayerData;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LevelServiceTest {

    /** Config where every level costs a flat 100 XP, capped at the given max level. */
    private static PluginConfig flatConfig(int maxLevel) {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("settings.max-level", maxLevel);
        yaml.set("level-xp.formula.base", 100D);
        yaml.set("level-xp.formula.increase-per-level", 0D);
        yaml.set("level-xp.formula.multiplier", 1D);
        return new PluginConfig(yaml);
    }

    private static PlayerData player(int level, long xp) {
        return new PlayerData(UUID.randomUUID(), "Tester", level, xp, Set.of(), Set.of());
    }

    @Test
    void addXpLevelsUpAtExactThreshold() {
        LevelService service = new LevelService(flatConfig(10));
        PlayerData data = player(1, 0);

        LevelChangeResult result = service.addXp(data, 100);

        assertEquals(2, data.level());
        assertEquals(0, data.xp());
        assertEquals(List.of(2), result.gainedLevels());
    }

    @Test
    void addXpCarriesRemainderIntoNextLevel() {
        LevelService service = new LevelService(flatConfig(10));
        PlayerData data = player(1, 0);

        service.addXp(data, 150);

        assertEquals(2, data.level());
        assertEquals(50, data.xp());
    }

    @Test
    void addXpCanGainMultipleLevelsAtOnce() {
        LevelService service = new LevelService(flatConfig(10));
        PlayerData data = player(1, 0);

        LevelChangeResult result = service.addXp(data, 350);

        assertEquals(4, data.level());
        assertEquals(50, data.xp());
        assertEquals(List.of(2, 3, 4), result.gainedLevels());
    }

    @Test
    void addXpStopsAtMaxLevel() {
        LevelService service = new LevelService(flatConfig(3));
        PlayerData data = player(1, 0);

        service.addXp(data, 10_000);

        assertEquals(3, data.level());
    }

    @Test
    void loweringConfiguredCapDoesNotEraseAnExistingHigherLevel() {
        LevelService service = new LevelService(flatConfig(50));
        PlayerData data = player(80, 25);

        service.addXp(data, 10);

        assertEquals(80, data.level());
        assertEquals(35, data.xp());
    }

    @Test
    void addXpTreatsNegativeAmountAsZero() {
        LevelService service = new LevelService(flatConfig(10));
        PlayerData data = player(2, 50);

        LevelChangeResult result = service.addXp(data, -500);

        assertEquals(2, data.level());
        assertEquals(50, data.xp());
        assertEquals(0, result.xpChanged());
    }

    @Test
    void addXpDoesNotOverflowNearLongMax() {
        LevelService service = new LevelService(flatConfig(5));
        PlayerData data = player(1, Long.MAX_VALUE - 5);

        service.addXp(data, 1_000);

        assertEquals(5, data.level());
        assertTrue(data.xp() >= 0);
    }

    @Test
    void removeXpStaysWithinLevel() {
        LevelService service = new LevelService(flatConfig(10));
        PlayerData data = player(3, 80);

        service.removeXp(data, 30);

        assertEquals(3, data.level());
        assertEquals(50, data.xp());
    }

    @Test
    void removeXpDeLevelsAndKeepsTotalConsistent() {
        LevelService service = new LevelService(flatConfig(10));
        PlayerData data = player(2, 50); // total: 100 + 50 = 150

        service.removeXp(data, 100); // total should become 50

        assertEquals(1, data.level());
        assertEquals(50, data.xp());
        assertEquals(50, service.totalXp(data));
    }

    @Test
    void removeXpFloorsAtLevelOneWithZeroXp() {
        LevelService service = new LevelService(flatConfig(10));
        PlayerData data = player(1, 30);

        service.removeXp(data, 10_000);

        assertEquals(1, data.level());
        assertEquals(0, data.xp());
    }

    @Test
    void totalXpSumsAllPreviousLevels() {
        LevelService service = new LevelService(flatConfig(10));
        PlayerData data = player(4, 25); // 3 levels * 100 + 25

        assertEquals(325, service.totalXp(data));
    }

    @Test
    void remainingXpIsZeroAtMaxLevel() {
        LevelService service = new LevelService(flatConfig(3));
        PlayerData data = player(3, 0);

        assertEquals(0, service.remainingXp(data));
        assertEquals(100, service.progressPercent(data));
    }

    @Test
    void progressPercentReflectsPartialProgress() {
        LevelService service = new LevelService(flatConfig(10));
        PlayerData data = player(1, 25);

        assertEquals(25, service.progressPercent(data));
    }

    @Test
    void sortTopOrdersByTotalXpDescendingAndLimits() {
        LevelService service = new LevelService(flatConfig(10));
        PlayerData low = player(1, 10);
        PlayerData mid = player(2, 0);
        PlayerData high = player(5, 99);

        List<PlayerData> top = service.sortTop(List.of(low, high, mid), 2);

        assertEquals(List.of(high, mid), top);
    }
}
