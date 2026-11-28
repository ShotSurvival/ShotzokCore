package com.shotzok.settings;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.destroystokyo.paper.event.entity.SlimeTargetLivingEntityEvent;
import io.papermc.paper.event.entity.WardenAngerChangeEvent;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.PigZombieAngerEvent;
import org.junit.jupiter.api.Test;

class SettingsListenerSpecialMobTargetingTest {
    @Test
    void blocksWardenAngerForAPlayerWithMobTargetingDisabled() {
        Fixture fixture = fixture();
        WardenAngerChangeEvent event = mock(WardenAngerChangeEvent.class);
        when(event.getTarget()).thenReturn(fixture.player());

        fixture.listener().onWardenAnger(event);

        verify(event).setCancelled(true);
    }

    @Test
    void blocksPaperSlimeTargetingForAPlayerWithMobTargetingDisabled() {
        Fixture fixture = fixture();
        SlimeTargetLivingEntityEvent event = mock(SlimeTargetLivingEntityEvent.class);
        when(event.getTarget()).thenReturn(fixture.player());

        fixture.listener().onSlimeTarget(event);

        verify(event).setCancelled(true);
    }

    @Test
    void blocksPigZombieAngerForAPlayerWithMobTargetingDisabled() {
        Fixture fixture = fixture();
        PigZombieAngerEvent event = mock(PigZombieAngerEvent.class);
        when(event.getTarget()).thenReturn(fixture.player());

        fixture.listener().onPigZombieAnger(event);

        verify(event).setCancelled(true);
    }

    private Fixture fixture() {
        Player player = mock(Player.class);
        SettingsService service = mock(SettingsService.class);
        when(service.get(player)).thenReturn(settings(false, true));
        SettingsListener listener = new SettingsListener(
                mock(ShotzokSettingsPlugin.class),
                service,
                mock(SettingsController.class));
        return new Fixture(listener, player);
    }

    private PlayerSettings settings(boolean mobTargeting, boolean phantomTargeting) {
        return new PlayerSettings(
                true, true, true, true, true,
                true, true, true, true, true,
                true, false, true, true,
                mobTargeting, phantomTargeting,
                false, false, false,
                true, true, true, true);
    }

    private record Fixture(SettingsListener listener, Player player) {
    }
}
