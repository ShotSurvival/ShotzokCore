package com.shotzok.settings;

import java.nio.file.*;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SettingsSellCashTest {
    @TempDir Path directory;

    @Test void preferenceDefaultsOnPersistsOffAndOtherTogglesPreserveIt() throws Exception {
        var plugin = plugin(); var player = UUID.randomUUID();
        var service = new SettingsService(plugin); service.load();
        assertTrue(service.get(player).sellCashPayout());
        var disabled = SettingsKeys.withValue(service.get(player), SettingsKeys.SELL_CASH_PAYOUT, false);
        assertTrue(service.set(player, SettingsKeys.toggled(disabled, SettingsKeys.PAYMENT_CHAT_MESSAGES)).get(5, TimeUnit.SECONDS));
        service.shutdown();
        var reopened = new SettingsService(plugin); reopened.load();
        try {
            assertFalse(reopened.get(player).sellCashPayout());
            assertFalse(reopened.get(player).paymentChatMessages());
            assertTrue(reopened.get(player).receivePayments());
        } finally { reopened.shutdown(); }
    }

    @Test void failedPreferenceSaveRestoresLastDurableChoice() throws Exception {
        var service = new SettingsService(plugin()); service.load(); var player = UUID.randomUUID();
        try {
            var disabled = SettingsKeys.withValue(service.get(player), SettingsKeys.SELL_CASH_PAYOUT, false);
            assertTrue(service.set(player, disabled).get(5, TimeUnit.SECONDS));
            Files.delete(directory.resolve("data.yml")); Files.createDirectory(directory.resolve("data.yml"));
            assertFalse(service.set(player, SettingsKeys.toggled(disabled, SettingsKeys.SELL_CASH_PAYOUT)).get(5, TimeUnit.SECONDS));
            assertFalse(service.get(player).sellCashPayout());
        } finally { service.shutdown(); }
    }

    private ShotzokSettingsPlugin plugin() {
        var plugin = mock(ShotzokSettingsPlugin.class);
        when(plugin.getDataFolder()).thenReturn(directory.toFile());
        when(plugin.getConfig()).thenReturn(new YamlConfiguration());
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger()); return plugin;
    }
}
