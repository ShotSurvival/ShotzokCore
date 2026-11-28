package com.shotzok.keyshop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.io.TempDir;

class KeyShopConfigSafetyTest {
    @TempDir
    Path temporaryDirectory;
    @BeforeAll
    static void bootstrap() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void ownerCatalogDeletionCustomOrderAndUnknownDataRemainUntouched()
            throws Exception {
        YamlConfiguration config = bundled();
        String removed = config.getConfigurationSection("colors")
                .getKeys(false).iterator().next();
        config.set("colors." + removed, null);
        config.set("owner-extension.order", List.of("second", "first"));
        String before = config.saveToString();

        ShotzokKeyShopPlugin.validateConfig(config);

        assertEquals(before, config.saveToString());
        assertFalse(config.contains("colors." + removed));
        assertEquals(
                List.of("second", "first"),
                config.getStringList("owner-extension.order"));
    }

    @Test
    void invalidProductPriceAndMaterialFailBeforeAnyIssuance() throws Exception {
        YamlConfiguration invalidPrice = bundled();
        String color = invalidPrice.getConfigurationSection("colors")
                .getKeys(false).iterator().next();
        invalidPrice.set("colors." + color + ".price", "free");
        assertThrows(
                IOException.class,
                () -> ShotzokKeyShopPlugin.validateConfig(invalidPrice));

        YamlConfiguration invalidMaterial = bundled();
        String gear = invalidMaterial.getConfigurationSection("gear")
                .getKeys(false).iterator().next();
        invalidMaterial.set("gear." + gear + ".material", "NOT_A_REAL_ITEM");
        assertThrows(
                IOException.class,
                () -> ShotzokKeyShopPlugin.validateConfig(invalidMaterial));
    }

    @Test
    void invalidCatalogCreatesNoPrivateProvenanceOrRewardState()
            throws Exception {
        YamlConfiguration invalid = bundled();
        String color = invalid.getConfigurationSection("colors")
                .getKeys(false).iterator().next();
        invalid.set("colors." + color + ".price", "free");
        Files.writeString(
                temporaryDirectory.resolve("keyshop.yml"),
                invalid.saveToString(),
                StandardCharsets.UTF_8);
        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        when(plugin.getDataFolder()).thenReturn(temporaryDirectory.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(plugin.getResource("keyshop.yml")).thenAnswer(ignored ->
                getClass().getClassLoader().getResourceAsStream("keyshop.yml"));

        new ShotzokKeyShopPlugin(plugin).onEnable();

        verify(plugin, never()).getServer();
        assertFalse(Files.exists(
                temporaryDirectory.resolve("data").resolve("private")));
    }

    @Test
    void isolatedRuntimeFixturePassesCatalogValidationWithoutMutation()
            throws Exception {
        String fixtureRoot = System.getenv("SHOTZOK_A4_RUNTIME_FIXTURES");
        Assumptions.assumeTrue(fixtureRoot != null && !fixtureRoot.isBlank());
        Path fixture = Path.of(fixtureRoot).resolve("keyshop.yml");
        Assumptions.assumeTrue(Files.isRegularFile(fixture));
        byte[] before = Files.readAllBytes(fixture);
        YamlConfiguration runtime = YamlConfiguration.loadConfiguration(
                fixture.toFile());

        ShotzokKeyShopPlugin.validateConfig(runtime);

        assertEquals(true, java.util.Arrays.equals(
                before, Files.readAllBytes(fixture)));
    }

    private static YamlConfiguration bundled() throws Exception {
        try (InputStream stream = KeyShopConfigSafetyTest.class
                .getClassLoader().getResourceAsStream("keyshop.yml")) {
            if (stream == null) {
                throw new IllegalStateException("Bundled keyshop config is missing.");
            }
            return YamlConfiguration.loadConfiguration(
                    new InputStreamReader(stream, StandardCharsets.UTF_8));
        }
    }
}
