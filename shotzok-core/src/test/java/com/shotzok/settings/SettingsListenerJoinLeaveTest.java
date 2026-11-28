package com.shotzok.settings;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.UUID;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.junit.jupiter.api.Test;

class SettingsListenerJoinLeaveTest {
    @Test
    void joinMessagesAreAlwaysSuppressed() {
        SettingsListener listener = listener(mock(ShotzokSettingsPlugin.class));
        PlayerJoinEvent event = mock(PlayerJoinEvent.class);

        listener.onJoinMessage(event);

        verify(event).joinMessage(null);
    }

    @Test
    void quitMessagesAreAlwaysSuppressedAndDialogStateIsCleared() {
        ShotzokSettingsPlugin plugin = mock(ShotzokSettingsPlugin.class);
        SettingsListener listener = listener(plugin);
        PlayerQuitEvent event = mock(PlayerQuitEvent.class);
        Player player = mock(Player.class);
        UUID playerId = UUID.randomUUID();
        when(event.getPlayer()).thenReturn(player);
        when(player.getUniqueId()).thenReturn(playerId);

        listener.onQuitMessage(event);

        verify(event).quitMessage(null);
        verify(plugin).invalidateDialog(playerId);
    }

    private SettingsListener listener(ShotzokSettingsPlugin plugin) {
        return new SettingsListener(
                plugin,
                mock(SettingsService.class),
                mock(SettingsController.class));
    }
}
