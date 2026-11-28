package com.shotzok.advancementxp.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.shotzok.advancementxp.config.PluginConfig;
import com.shotzok.advancementxp.data.PlayerData;
import com.shotzok.advancementxp.data.PlayerDataService;
import java.util.Set;
import java.util.UUID;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

final class RebirthServiceTest {
    private PluginConfig config;
    private PlayerDataService dataService;
    private RebirthService service;

    @BeforeEach
    void setUp() {
        config = mock(PluginConfig.class);
        dataService = mock(PlayerDataService.class);
        when(config.bool("rebirth.enabled", true)).thenReturn(true);
        when(config.decimal("rebirth.xp-multiplier.base", 1D)).thenReturn(1D);
        when(config.decimal("rebirth.xp-multiplier.per-rebirth", 0.1D)).thenReturn(0.1D);
        when(config.decimal("rebirth.xp-multiplier.maximum", -1D)).thenReturn(-1D);
        when(config.bool("rebirth.xp-multiplier.sources.challenges", true)).thenReturn(true);
        service = new RebirthService(config, dataService);
    }

    @Test
    void multipliesGameplayXpAndRoundsDown() {
        PlayerData data = data(1, 1);

        assertEquals(82L, service.effectiveXp(data, 75L, RebirthService.XpSource.CHALLENGE));
        assertEquals(1.1D, service.xpMultiplier(data), 0.000_001D);
    }

    @Test
    void negativePerRebirthValuesCanReduceRewards() {
        when(config.decimal("rebirth.xp-multiplier.per-rebirth", 0.1D)).thenReturn(-0.15D);
        PlayerData data = data(1, 2);

        assertEquals(70L, service.effectiveXp(data, 100L, RebirthService.XpSource.CHALLENGE));
        assertEquals(0.7D, service.xpMultiplier(data), 0.000_001D);
    }

    @Test
    void negativeProgressionCannotCreateNegativeRewards() {
        when(config.decimal("rebirth.xp-multiplier.per-rebirth", 0.1D)).thenReturn(-2D);
        PlayerData data = data(1, 2);

        assertEquals(0L, service.effectiveXp(data, 100L, RebirthService.XpSource.CHALLENGE));
        assertEquals(0D, service.xpMultiplier(data));
    }

    @Test
    void successfulRebirthResetsProgressAndClaims() {
        Player player = mock(Player.class);
        PlayerData data = data(100, 2);
        data.setXp(55L);
        data.claimedRewards().addAll(Set.of(1, 50, 100));
        when(config.maxLevel()).thenReturn(100);
        when(config.integer("rebirth.required-level", 100)).thenReturn(100);
        when(config.integer("rebirth.maximum-rebirths", -1)).thenReturn(-1);
        when(dataService.get(player)).thenReturn(data);
        when(dataService.saveAndWait(data)).thenReturn(true);

        RebirthService.RebirthResult result = service.rebirth(player);

        assertEquals(RebirthService.RebirthResult.SUCCESS, result);
        assertEquals(1, data.level());
        assertEquals(0L, data.xp());
        assertEquals(3, data.rebirths());
        assertTrue(data.claimedRewards().isEmpty());
        verify(dataService).saveAndWait(data);
    }

    private PlayerData data(int level, int rebirths) {
        return new PlayerData(UUID.randomUUID(), "Tester", level, 0L, rebirths, Set.of(), Set.of());
    }
}
