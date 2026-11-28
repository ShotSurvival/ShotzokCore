package com.shotzok.settings;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.shotzok.core.ShotzokCorePlugin;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

class NightVisionCommandTest {
    @Test
    void commandPathTogglesTheSameDurableSettingAsTheMenu() {
        ShotzokSettingsPlugin plugin = mock(ShotzokSettingsPlugin.class);
        SettingsService service = mock(SettingsService.class);
        Player player = mock(Player.class);
        PlayerSettings disabled = defaults();
        when(plugin.getConfig()).thenReturn(new YamlConfiguration());
        when(service.get(player)).thenReturn(disabled);
        when(service.set(eq(player.getUniqueId()), any(PlayerSettings.class)))
                .thenReturn(CompletableFuture.completedFuture(true));
        SettingsController controller = new SettingsController(plugin, service);

        boolean enabled;
        try (MockedStatic<SettingsEffects> effects =
                     mockStatic(SettingsEffects.class)) {
            enabled = controller.toggle(
                    player, SettingsKeys.NIGHT_VISION, false);
            effects.verify(() ->
                    SettingsEffects.applyNightVision(player, true));
        }

        assertTrue(enabled);
        ArgumentCaptor<PlayerSettings> saved =
                ArgumentCaptor.forClass(PlayerSettings.class);
        verify(service).set(eq(player.getUniqueId()), saved.capture());
        assertTrue(saved.getValue().nightVision());
    }

    @Test
    void joinDefersNightVisionRestoreUntilAfterLoginEffectSync() {
        ShotzokSettingsPlugin plugin = mock(ShotzokSettingsPlugin.class);
        ShotzokCorePlugin bukkitPlugin = mock(ShotzokCorePlugin.class);
        SettingsService service = mock(SettingsService.class);
        SettingsController controller = mock(SettingsController.class);
        BukkitScheduler scheduler = mock(BukkitScheduler.class);
        PlayerJoinEvent event = mock(PlayerJoinEvent.class);
        Player player = mock(Player.class);
        when(plugin.bukkitPlugin()).thenReturn(bukkitPlugin);
        when(event.getPlayer()).thenReturn(player);
        when(player.isOnline()).thenReturn(true);
        SettingsListener listener = new SettingsListener(
                plugin, service, controller);

        PlayerSettings enabled = SettingsKeys.withValue(
                defaults(), SettingsKeys.NIGHT_VISION, true);
        when(service.get(player)).thenReturn(enabled);

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
             MockedStatic<SettingsEffects> effects =
                     mockStatic(SettingsEffects.class)) {
            bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
            listener.onJoin(event);

            effects.verifyNoInteractions();
            ArgumentCaptor<Runnable> restore =
                    ArgumentCaptor.forClass(Runnable.class);
            verify(scheduler).runTaskLater(
                    eq(bukkitPlugin), restore.capture(), eq(1L));
            restore.getValue().run();
            effects.verify(() -> SettingsEffects.apply(player, enabled));
        }
    }

    private PlayerSettings defaults() {
        return new PlayerSettings(
                true, true, true, true, true,
                true, true, true, true, true,
                true, false, true, true,
                true, true, false, false, true,
                true, true, true, true);
    }
}
