package com.shotzok.settings;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SettingsReceivePaymentsTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void defaultsAcceptingAndPersistsDurablyAcrossRestart() throws Exception {
        ShotzokSettingsPlugin plugin = mock(ShotzokSettingsPlugin.class);
        when(plugin.getDataFolder()).thenReturn(temporaryDirectory.toFile());
        when(plugin.getConfig()).thenReturn(new YamlConfiguration());
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        UUID player = UUID.fromString("00000000-0000-0000-0000-000000000212");

        SettingsService first = new SettingsService(plugin);
        first.load();
        assertTrue(first.receivePayments(player));
        assertTrue(first.setReceivePayments(player, false).get(5, TimeUnit.SECONDS));
        first.shutdown();

        SettingsService restarted = new SettingsService(plugin);
        restarted.load();
        assertFalse(restarted.receivePayments(player));
        restarted.shutdown();
    }

    @Test
    void rapidAlternatingWritesPersistTheNewestPreference() throws Exception {
        ShotzokSettingsPlugin plugin = mock(ShotzokSettingsPlugin.class);
        when(plugin.getDataFolder()).thenReturn(temporaryDirectory.toFile());
        when(plugin.getConfig()).thenReturn(new YamlConfiguration());
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        UUID player = UUID.fromString("00000000-0000-0000-0000-000000000213");
        SettingsService service = new SettingsService(plugin);
        service.load();

        List<CompletableFuture<Boolean>> writes = new ArrayList<>();
        for (int index = 0; index < 100; index++) {
            writes.add(service.setReceivePayments(player, index % 2 == 0));
        }
        CompletableFuture.allOf(writes.toArray(CompletableFuture[]::new))
                .get(5, TimeUnit.SECONDS);
        assertFalse(service.receivePayments(player));
        service.shutdown();

        SettingsService restarted = new SettingsService(plugin);
        restarted.load();
        assertFalse(restarted.receivePayments(player));
        restarted.shutdown();
    }

    @Test
    void failedWriteRestoresLastDurablePrivacyPreference() throws Exception {
        ShotzokSettingsPlugin plugin = mock(ShotzokSettingsPlugin.class);
        when(plugin.getDataFolder()).thenReturn(temporaryDirectory.toFile());
        when(plugin.getConfig()).thenReturn(new YamlConfiguration());
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        UUID player = UUID.fromString("00000000-0000-0000-0000-000000000214");
        SettingsService service = new SettingsService(plugin);
        service.load();
        assertTrue(service.setReceivePayments(player, false)
                .get(5, TimeUnit.SECONDS));

        Path dataFile = temporaryDirectory.resolve("data.yml");
        Files.delete(dataFile);
        Files.createDirectory(dataFile);
        assertFalse(service.setReceivePayments(player, true)
                .get(5, TimeUnit.SECONDS));
        assertFalse(service.receivePayments(player));
        service.shutdown();
    }
}
