package com.shotzok.settings;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityTargetLivingEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerAdvancementDoneEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Vanished players and managed event worlds never reach the Settings rebroadcast. */
class SettingsListenerHiddenPlayersTest {
    @ParameterizedTest
    @CsvSource({"false,false,true", "true,false,false", "false,true,false", "true,true,false"})
    void deathMessagesSkipVanishedPlayersAndEventWorlds(
            boolean vanished, boolean eventWorld, boolean broadcast) {
        ShotzokSettingsPlugin plugin = mock(ShotzokSettingsPlugin.class);
        SettingsService service = mock(SettingsService.class);
        Player dead = mock(Player.class);
        Player viewer = mock(Player.class);
        when(service.get(viewer)).thenReturn(settings(true));
        when(plugin.isVanished(dead)).thenReturn(vanished);
        when(plugin.inManagedEventWorld(dead)).thenReturn(eventWorld);
        PlayerDeathEvent event = mock(PlayerDeathEvent.class);
        Component message = Component.text("dead died");
        when(event.deathMessage()).thenReturn(message);
        when(event.getEntity()).thenReturn(dead);

        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getOnlinePlayers).thenAnswer(call -> List.of(viewer));
            new SettingsListener(plugin, service, mock(SettingsController.class))
                    .onDeathMessage(event);
        }

        verify(event).deathMessage(null);
        if (broadcast) {
            verify(viewer).sendMessage(message);
        } else {
            verify(viewer, never()).sendMessage(any(Component.class));
        }
    }

    @Test
    void vanishedPlayersAdvancementIsNotAnnounced() {
        ShotzokSettingsPlugin plugin = mock(ShotzokSettingsPlugin.class);
        SettingsService service = mock(SettingsService.class);
        Player achiever = mock(Player.class);
        Player viewer = mock(Player.class);
        when(service.get(viewer)).thenReturn(settings(true));
        when(plugin.isVanished(achiever)).thenReturn(true);
        PlayerAdvancementDoneEvent event = mock(PlayerAdvancementDoneEvent.class);
        when(event.message()).thenReturn(Component.text("made an advancement"));
        when(event.getPlayer()).thenReturn(achiever);

        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getOnlinePlayers).thenAnswer(call -> List.of(viewer));
            new SettingsListener(plugin, service, mock(SettingsController.class))
                    .onAdvancementMessage(event);
        }

        verify(event).message(null);
        verify(viewer, never()).sendMessage(any(Component.class));
    }

    @Test
    void mobsNeverTargetVanishedPlayersEvenWithTargetingEnabled() {
        ShotzokSettingsPlugin plugin = mock(ShotzokSettingsPlugin.class);
        SettingsService service = mock(SettingsService.class);
        Player player = mock(Player.class);
        when(service.get(player)).thenReturn(settings(true));
        when(plugin.isVanished(player)).thenReturn(true);
        EntityTargetLivingEntityEvent event = mock(EntityTargetLivingEntityEvent.class);
        when(event.getTarget()).thenReturn(player);
        when(event.getEntity()).thenReturn(mock(Mob.class));

        new SettingsListener(plugin, service, mock(SettingsController.class)).onMobTarget(event);

        verify(event).setCancelled(true);
    }

    @Test
    void visiblePlayersWithTargetingEnabledStillGetTargeted() {
        ShotzokSettingsPlugin plugin = mock(ShotzokSettingsPlugin.class);
        SettingsService service = mock(SettingsService.class);
        Player player = mock(Player.class);
        when(service.get(player)).thenReturn(settings(true));
        EntityTargetLivingEntityEvent event = mock(EntityTargetLivingEntityEvent.class);
        when(event.getTarget()).thenReturn(player);
        when(event.getEntity()).thenReturn(mock(Mob.class));

        new SettingsListener(plugin, service, mock(SettingsController.class)).onMobTarget(event);

        verify(event, never()).setCancelled(true);
    }

    private static PlayerSettings settings(boolean enabled) {
        return new PlayerSettings(
                true, true, enabled, true, true,
                true, true, true, true, true,
                true, false, enabled, true,
                true, true,
                false, false, false,
                true, true, true, true);
    }
}
