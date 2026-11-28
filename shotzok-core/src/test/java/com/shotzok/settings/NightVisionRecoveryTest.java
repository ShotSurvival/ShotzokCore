package com.shotzok.settings;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityPotionEffectEvent;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import static org.mockito.Mockito.*;

class NightVisionRecoveryTest {
    @BeforeAll static void bootstrap() {
        PaperRegistryTestBootstrap.install();
        Assertions.assertNotNull(PotionEffectType.NIGHT_VISION);
    }

    @ParameterizedTest
    @CsvSource({"TOTEM,CLEARED", "MILK,CLEARED", "COMMAND,CLEARED", "PLUGIN,REMOVED", "EXPIRATION,REMOVED"})
    void restoresEnabledNightVisionAfterTheRemovalCompletes(EntityPotionEffectEvent.Cause cause,
                                                           EntityPotionEffectEvent.Action action) {
        Fixture f = fixture();
        when(f.event.getCause()).thenReturn(cause);
        when(f.event.getAction()).thenReturn(action);
        try (var bukkit = mockStatic(Bukkit.class); var effects = mockStatic(SettingsEffects.class)) {
            bukkit.when(Bukkit::getScheduler).thenReturn(f.scheduler);
            f.listener.onNightVisionRemoved(f.event);
            effects.verifyNoInteractions();
            Runnable task = scheduled(f);
            task.run();
            effects.verify(() -> SettingsEffects.applyNightVision(f.player, true));
            verify(f.event, never()).setCancelled(anyBoolean());
            verify(f.service, never()).set(any(), any());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"off", "offline", "dead", "effect-present"})
    void delayedRestoreRespectsCurrentPlayerState(String state) {
        Fixture f = fixture();
        try (var bukkit = mockStatic(Bukkit.class); var effects = mockStatic(SettingsEffects.class)) {
            bukkit.when(Bukkit::getScheduler).thenReturn(f.scheduler);
            f.listener.onNightVisionRemoved(f.event);
            Runnable task = scheduled(f);
            switch (state) {
                case "off" -> when(f.settings.nightVision()).thenReturn(false);
                case "offline" -> when(f.player.isOnline()).thenReturn(false);
                case "dead" -> when(f.player.isDead()).thenReturn(true);
                case "effect-present" -> when(f.player.hasPotionEffect(PotionEffectType.NIGHT_VISION)).thenReturn(true);
            }
            task.run();
            effects.verifyNoInteractions();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"off", "cancelled", "added", "changed", "different-effect"})
    void ignoresUnrelatedChangesAndDisabledPreference(String state) {
        Fixture f = fixture();
        switch (state) {
            case "off" -> when(f.settings.nightVision()).thenReturn(false);
            case "cancelled" -> when(f.event.isCancelled()).thenReturn(true);
            case "added" -> when(f.event.getAction()).thenReturn(EntityPotionEffectEvent.Action.ADDED);
            case "changed" -> when(f.event.getAction()).thenReturn(EntityPotionEffectEvent.Action.CHANGED);
            case "different-effect" -> when(f.event.getModifiedType()).thenReturn(mock(PotionEffectType.class));
        }
        try (var bukkit = mockStatic(Bukkit.class); var effects = mockStatic(SettingsEffects.class)) {
            bukkit.when(Bukkit::getScheduler).thenReturn(f.scheduler);
            f.listener.onNightVisionRemoved(f.event);
            verifyNoInteractions(f.scheduler);
            effects.verifyNoInteractions();
        }
    }

    private static Runnable scheduled(Fixture f) {
        var task = ArgumentCaptor.forClass(Runnable.class);
        verify(f.scheduler).runTaskLater(eq(f.core), task.capture(), eq(1L));
        return task.getValue();
    }

    private static Fixture fixture() {
        ShotzokSettingsPlugin plugin = mock(ShotzokSettingsPlugin.class);
        ShotzokCorePlugin core = mock(ShotzokCorePlugin.class);
        when(plugin.bukkitPlugin()).thenReturn(core);
        SettingsService service = mock(SettingsService.class);
        Player player = mock(Player.class);
        when(player.isOnline()).thenReturn(true);
        PlayerSettings settings = mock(PlayerSettings.class);
        when(settings.nightVision()).thenReturn(true);
        when(service.get(player)).thenReturn(settings);
        EntityPotionEffectEvent event = mock(EntityPotionEffectEvent.class);
        when(event.getEntity()).thenReturn(player);
        when(event.getModifiedType()).thenReturn(PotionEffectType.NIGHT_VISION);
        when(event.getAction()).thenReturn(EntityPotionEffectEvent.Action.CLEARED);
        return new Fixture(new SettingsListener(plugin, service, mock(SettingsController.class)), core,
                service, settings, player, event, mock(BukkitScheduler.class));
    }
    private record Fixture(SettingsListener listener, ShotzokCorePlugin core, SettingsService service,
                           PlayerSettings settings, Player player, EntityPotionEffectEvent event, BukkitScheduler scheduler) { }
}
