package com.shotzok.economy.money.config;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.ShotzokMoneyModule;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MoneyConfigLoaderTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void packagedSecureDefaultRequiresWal() throws Exception {
        String defaults = defaultResource();
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString(defaults);

        assertTrue(yaml.isBoolean("database.require-wal"));
        assertTrue(yaml.getBoolean("database.require-wal"));
        assertEquals(
                MoneyAmount.parse("1000000000000.00"),
                MoneyAmount.parse(yaml.getString("limits.maximum-transaction")));
    }

    @Test
    void existingConfigCannotDisableWalOrStartTheMoneyModule() throws Exception {
        String insecure = defaultResource().replace(
                "require-wal: true",
                "require-wal: false");
        Files.writeString(
                temporaryDirectory.resolve(MoneyConfigLoader.RESOURCE_NAME),
                insecure,
                StandardCharsets.UTF_8);

        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        Logger logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        when(plugin.getDataFolder()).thenReturn(temporaryDirectory.toFile());
        when(plugin.getLogger()).thenReturn(logger);

        IOException failure = assertThrows(
                IOException.class,
                () -> new MoneyConfigLoader(plugin).load());
        assertTrue(failure.getMessage().contains("WAL mode is a mandatory"));

        ShotzokMoneyModule module = new ShotzokMoneyModule(plugin);
        module.onEnable();
        assertTrue(module.service().isEmpty());
        assertFalse(Files.exists(
                temporaryDirectory.resolve("data").resolve("economy").resolve("money.db")));
    }

    private String defaultResource() throws IOException {
        try (InputStream resource = MoneyConfigLoaderTest.class
                .getClassLoader()
                .getResourceAsStream(MoneyConfigLoader.RESOURCE_NAME)) {
            if (resource == null) {
                throw new IOException("Packaged economy.yml test resource is missing.");
            }
            return new String(resource.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
