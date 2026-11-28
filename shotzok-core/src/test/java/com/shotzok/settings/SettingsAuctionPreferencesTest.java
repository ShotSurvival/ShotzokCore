package com.shotzok.settings;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class SettingsAuctionPreferencesTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void allThreeDefaultsAreOnAndPersistDurably() throws Exception {
        ShotzokSettingsPlugin plugin = mock(ShotzokSettingsPlugin.class);
        when(plugin.getDataFolder()).thenReturn(temporaryDirectory.toFile());
        when(plugin.getConfig()).thenReturn(new YamlConfiguration());
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        UUID player = UUID.fromString("00000000-0000-0000-0000-000000000215");

        SettingsService first = new SettingsService(plugin);
        first.load();
        PlayerSettings defaults = first.get(player);
        assertTrue(defaults.auctionPurchaseConfirmation());
        assertTrue(defaults.auctionSounds());
        assertTrue(defaults.auctionSoldNotifications());

        PlayerSettings disabled = SettingsKeys.withValue(
                SettingsKeys.withValue(
                        SettingsKeys.withValue(
                                defaults,
                                SettingsKeys.AUCTION_PURCHASE_CONFIRMATION,
                                false),
                        SettingsKeys.AUCTION_SOUNDS,
                        false),
                SettingsKeys.AUCTION_SOLD_NOTIFICATIONS,
                false);
        assertTrue(first.set(player, disabled).get(5, TimeUnit.SECONDS));
        first.shutdown();

        SettingsService restarted = new SettingsService(plugin);
        restarted.load();
        assertFalse(restarted.auctionPurchaseConfirmation(player));
        assertFalse(restarted.auctionSounds(player));
        assertFalse(restarted.auctionSoldNotifications(player));
        restarted.shutdown();
    }
}
