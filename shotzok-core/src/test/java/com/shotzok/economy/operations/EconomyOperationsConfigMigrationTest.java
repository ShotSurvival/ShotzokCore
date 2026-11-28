package com.shotzok.economy.operations;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.shotzok.core.ShotzokCorePlugin;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.io.TempDir;

final class EconomyOperationsConfigMigrationTest {
    @TempDir
    Path temporary;

    @Test
    void currentMigrationNeverRestoresAnOwnerDeletedHelpEntry() throws Exception {
        YamlConfiguration defaults = bundled();
        YamlConfiguration current = bundled();
        current.set("messages.money-help-add", null);

        assertFalse(EconomyOperationsConfigLoader.migrateHelp(current, defaults));
        assertFalse(current.contains("messages.money-help-add"));
    }

    @Test
    void malformedMigrationVersionFailsClosed() throws Exception {
        YamlConfiguration current = bundled();
        current.set("config-migrations.admin-help", "one");
        assertThrows(
                IOException.class,
                () -> EconomyOperationsConfigLoader.migrateHelp(current, bundled()));
    }

    @Test
    void legacyConfigAddsHelpOnceWhilePreservingOwnerValues() throws Exception {
        YamlConfiguration defaults = bundled();
        YamlConfiguration current = legacy(bundled());
        current.set("messages.usage-money", "<green>owner value");

        assertTrue(EconomyOperationsConfigLoader.migrateHelp(current, defaults));
        assertEquals(2, current.getInt("config-migrations.admin-help"));
        assertEquals("<green>owner value", current.getString("messages.usage-money"));
        assertTrue(current.isString("messages.money-help-add"));

        current.set("messages.money-help-add", null);
        assertFalse(EconomyOperationsConfigLoader.migrateHelp(current, defaults));
        assertFalse(current.contains("messages.money-help-add"));
    }

    @Test
    void loaderBacksUpBeforeMigratingAndThenFailsClosedOnDeletedHelp()
            throws Exception {
        byte[] resource = resourceBytes();
        YamlConfiguration legacy = legacy(load(resource));
        Path file = temporary.resolve(EconomyOperationsConfigLoader.RESOURCE_NAME);
        Files.writeString(file, legacy.saveToString(), StandardCharsets.UTF_8);

        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        when(plugin.getDataFolder()).thenReturn(temporary.toFile());
        when(plugin.getResource(EconomyOperationsConfigLoader.RESOURCE_NAME))
                .thenAnswer(ignored -> new ByteArrayInputStream(resource));
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());

        EconomyOperationsConfig loaded = new EconomyOperationsConfigLoader(plugin).load();
        assertEquals(
                "shotzokcore.money.admin.inspect",
                loaded.moneyInspectPermission());
        Path backups = temporary.resolve("backups").resolve("configs");
        try (var files = Files.list(backups)) {
            assertEquals(1L, files.filter(Files::isRegularFile).count());
        }

        YamlConfiguration migrated = YamlConfiguration.loadConfiguration(file.toFile());
        assertEquals(2, migrated.getInt("config-migrations.admin-help"));
        migrated.set("messages.money-help-add", null);
        migrated.save(file.toFile());

        assertThrows(
                IOException.class,
                () -> new EconomyOperationsConfigLoader(plugin).load());
        try (var files = Files.list(backups)) {
            assertEquals(1L, files.filter(Files::isRegularFile).count());
        }
    }

    @Test
    void versionOneReplacesOnlyShippedTechnicalUxAndPreservesOwnerCopy()
            throws Exception {
        YamlConfiguration defaults = bundled();
        YamlConfiguration current = bundled();
        current.set("config-migrations.admin-help", 1);
        current.set("messages.confirmation-preview",
                "<yellow>Preview:</yellow> <white>%operation% %amount% for %player% (%uuid%); old %old%, result %result%. Reason: %reason%</white> <green>Confirm with %command%</green>");
        current.set("messages.money-help-add", "<green>Owner custom add help");
        current.set("messages.money-help-cancel", null);

        assertTrue(EconomyOperationsConfigLoader.migrateHelp(current, defaults));

        assertEquals(2, current.getInt("config-migrations.admin-help"));
        assertFalse(current.getString("messages.confirmation-preview").contains("%uuid%"));
        assertFalse(current.getString("messages.confirmation-preview").contains("%command%"));
        assertEquals("<green>Owner custom add help",
                current.getString("messages.money-help-add"));
        assertEquals(defaults.getString("messages.money-help-cancel"),
                current.getString("messages.money-help-cancel"));
        assertTrue(current.isString("messages.confirmation-confirm-button"));
    }

    @Test
    void isolatedRuntimeFixtureLoadsTypedAndRemainsByteStable()
            throws Exception {
        String fixtureRoot = System.getenv("SHOTZOK_A4_RUNTIME_FIXTURES");
        Assumptions.assumeTrue(fixtureRoot != null && !fixtureRoot.isBlank());
        Path fixture = Path.of(fixtureRoot).resolve(
                EconomyOperationsConfigLoader.RESOURCE_NAME);
        Assumptions.assumeTrue(Files.isRegularFile(fixture));
        Path target = temporary.resolve(
                EconomyOperationsConfigLoader.RESOURCE_NAME);
        Files.copy(fixture, target);
        byte[] resource = resourceBytes();
        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        when(plugin.getDataFolder()).thenReturn(temporary.toFile());
        when(plugin.getResource(EconomyOperationsConfigLoader.RESOURCE_NAME))
                .thenAnswer(ignored -> new ByteArrayInputStream(resource));
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        EconomyOperationsConfigLoader loader =
                new EconomyOperationsConfigLoader(plugin);

        EconomyOperationsConfig loaded = loader.load();
        byte[] stable = Files.readAllBytes(target);
        loader.load();

        assertTrue(loaded.enabled());
        assertArrayEquals(stable, Files.readAllBytes(target));
    }

    private static YamlConfiguration legacy(YamlConfiguration source) {
        source.set("config-migrations.admin-help", null);
        ConfigurationSection messages = source.getConfigurationSection("messages");
        for (String key : messages.getKeys(false)) {
            if (key.startsWith("money-help-") || key.startsWith("auction-help-")) {
                messages.set(key, null);
            }
        }
        return source;
    }

    private static YamlConfiguration bundled() throws IOException {
        return load(resourceBytes());
    }

    private static byte[] resourceBytes() throws IOException {
        try (var stream = EconomyOperationsConfigMigrationTest.class
                .getClassLoader()
                .getResourceAsStream(EconomyOperationsConfigLoader.RESOURCE_NAME)) {
            if (stream == null) {
                throw new IOException("Bundled economy operations config is missing.");
            }
            return stream.readAllBytes();
        }
    }

    private static YamlConfiguration load(byte[] bytes) {
        return YamlConfiguration.loadConfiguration(new InputStreamReader(
                new ByteArrayInputStream(bytes), StandardCharsets.UTF_8));
    }
}
