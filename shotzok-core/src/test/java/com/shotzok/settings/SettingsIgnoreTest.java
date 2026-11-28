package com.shotzok.settings;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SettingsIgnoreTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void ignoreIsOneSidedAndPersistsAcrossRestart() throws Exception {
        ShotzokSettingsPlugin plugin = plugin();
        UUID owner = UUID.fromString("00000000-0000-0000-0000-000000000301");
        UUID target = UUID.fromString("00000000-0000-0000-0000-000000000302");

        SettingsService first = new SettingsService(plugin);
        first.load();
        assertFalse(first.isIgnoring(owner, target));
        assertTrue(first.setIgnoring(owner, target, true)
                .get(5, TimeUnit.SECONDS));
        assertTrue(first.isIgnoring(owner, target));
        assertFalse(first.isIgnoring(target, owner));
        first.shutdown();

        SettingsService restarted = new SettingsService(plugin);
        restarted.load();
        assertTrue(restarted.isIgnoring(owner, target));
        assertTrue(restarted.setIgnoring(owner, target, false)
                .get(5, TimeUnit.SECONDS));
        assertFalse(restarted.isIgnoring(owner, target));
        restarted.shutdown();
    }

    @Test
    void failedWriteRestoresDurableIgnoreList() throws Exception {
        ShotzokSettingsPlugin plugin = plugin();
        UUID owner = UUID.fromString("00000000-0000-0000-0000-000000000303");
        UUID target = UUID.fromString("00000000-0000-0000-0000-000000000304");
        SettingsService service = new SettingsService(plugin);
        service.load();
        assertTrue(service.setIgnoring(owner, target, true)
                .get(5, TimeUnit.SECONDS));

        Path dataFile = temporaryDirectory.resolve("data.yml");
        Files.delete(dataFile);
        Files.createDirectory(dataFile);
        assertFalse(service.setIgnoring(owner, target, false)
                .get(5, TimeUnit.SECONDS));
        assertTrue(service.isIgnoring(owner, target));
        service.shutdown();
    }

    /**
     * Ignore lookups run on the async chat thread and must never read the
     * non-thread-safe YAML tree: the lists are indexed at load.
     */
    @Test
    void ignoreLookupsAreServedFromTheLoadIndexWithoutTheYaml() throws Exception {
        UUID owner = UUID.fromString("00000000-0000-0000-0000-000000000305");
        UUID target = UUID.fromString("00000000-0000-0000-0000-000000000306");
        UUID stranger = UUID.fromString("00000000-0000-0000-0000-000000000307");
        Files.writeString(temporaryDirectory.resolve("data.yml"),
                owner + ":\n  ignored-players:\n  - " + target + "\n");
        SettingsService service = new SettingsService(plugin());
        service.load();

        java.lang.reflect.Field data = SettingsService.class.getDeclaredField("data");
        data.setAccessible(true);
        data.set(service, null);

        assertTrue(service.isIgnoring(owner, target));
        assertFalse(service.isIgnoring(owner, stranger));
        assertFalse(service.isIgnoring(stranger, owner));
        service.shutdown();
    }

    @Test
    void reloadWaitsForQueuedWritesBeforeRereadingTheFile() throws Exception {
        UUID owner = UUID.fromString("00000000-0000-0000-0000-000000000308");
        SettingsService service = new SettingsService(plugin());
        service.load();
        for (int index = 0; index < 25; index++) {
            // Deliberately not awaited: the reload must flush these itself.
            service.setIgnoring(owner, UUID.randomUUID(), true);
        }
        UUID last = UUID.fromString("00000000-0000-0000-0000-000000000309");
        service.setIgnoring(owner, last, true);

        service.load();

        assertTrue(service.isIgnoring(owner, last));
        assertTrue(service.ignoredPlayers(owner).size() == 26);
        service.shutdown();
    }

    private ShotzokSettingsPlugin plugin() {
        ShotzokSettingsPlugin plugin = mock(ShotzokSettingsPlugin.class);
        when(plugin.getDataFolder()).thenReturn(temporaryDirectory.toFile());
        when(plugin.getConfig()).thenReturn(new YamlConfiguration());
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        return plugin;
    }
}
