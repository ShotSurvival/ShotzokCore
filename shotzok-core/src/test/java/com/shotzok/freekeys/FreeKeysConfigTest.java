package com.shotzok.freekeys;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;

class FreeKeysConfigTest {
    @BeforeAll
    static void bootstrap() {
        PaperRegistryTestBootstrap.install();
    }

    @TempDir
    Path temporaryDirectory;
    @Test
    void bundledDefaultsExposeCampaignWizardAndThreeEligibilityModes() throws Exception {
        YamlConfiguration config = resource("free-keys.yml");

        assertEquals("MAX_PLAYTIME", config.getString("campaign.defaults.eligibility"));
        assertEquals(3_600L, config.getLong("campaign.defaults.maximum-playtime-seconds"));
        assertEquals(0L, config.getLong("campaign.defaults.new-player-window-seconds"));
        assertTrue(config.contains("menus.create.eligibility-all"));
        assertTrue(config.contains("menus.create.new-player-window"));
        assertTrue(config.contains("menus.create.maximum-playtime"));
        assertTrue(config.contains("menus.history.campaign-item"));
        assertTrue(config.contains("menus.claims.claim-item"));
    }

    @Test
    void adminPanelAndPermissionsExposeFreeKeysManagement() throws Exception {
        YamlConfiguration adminPanel = resource("admin-panel.yml");
        YamlConfiguration paperPlugin = resource("paper-plugin.yml");

        assertTrue(adminPanel.getBoolean("menus.main.free-keys.enabled"));
        assertEquals(19, adminPanel.getInt("menus.main.free-keys.slot"));
        assertTrue(paperPlugin.contains("permissions.shotzokcore.freekeys.use"));
        assertTrue(paperPlugin.contains("permissions.shotzokcore.freekeys.admin"));
        assertTrue(paperPlugin.contains("permissions.shotzokcore.freekeys.eligibility-bypass"));
    }

    @Test
    void validationPreservesOwnerDeletedCampaignPresentationAndUnknownData()
            throws Exception {
        YamlConfiguration config = resource("free-keys.yml");
        config.set("menus.create", null);
        config.set("owner-extension.order", java.util.List.of("second", "first"));
        String before = config.saveToString();

        ShotzokFreeKeysPlugin.validateConfig(config);

        assertEquals(before, config.saveToString());
        assertFalse(config.contains("menus.create"));
        assertEquals(
                java.util.List.of("second", "first"),
                config.getStringList("owner-extension.order"));
    }

    @Test
    void malformedCampaignValuesFailBeforeCampaignOrClaimStateCanOpen()
            throws Exception {
        YamlConfiguration config = resource("free-keys.yml");
        config.set("campaign.defaults.reward-keys", "many");

        assertThrows(
                java.io.IOException.class,
                () -> ShotzokFreeKeysPlugin.validateConfig(config));
    }

    @Test
    void invalidOwnerConfigCreatesNoCampaignOrClaimState() throws Exception {
        YamlConfiguration invalid = resource("free-keys.yml");
        invalid.set("campaign.defaults.reward-keys", "many");
        Files.writeString(
                temporaryDirectory.resolve("free-keys.yml"),
                invalid.saveToString(),
                StandardCharsets.UTF_8);
        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        when(plugin.getDataFolder()).thenReturn(temporaryDirectory.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(plugin.getResource("free-keys.yml")).thenAnswer(ignored ->
                getClass().getClassLoader().getResourceAsStream("free-keys.yml"));

        new ShotzokFreeKeysPlugin(plugin).onEnable();

        verify(plugin, never()).getServer();
        assertFalse(Files.exists(
                temporaryDirectory.resolve("data").resolve("free-keys.yml")));
    }

    @Test
    void isolatedRuntimeFixturePassesFeatureValidationWithoutMutation()
            throws Exception {
        String fixtureRoot = System.getenv("SHOTZOK_A4_RUNTIME_FIXTURES");
        Assumptions.assumeTrue(fixtureRoot != null && !fixtureRoot.isBlank());
        Path fixture = Path.of(fixtureRoot).resolve("free-keys.yml");
        Assumptions.assumeTrue(Files.isRegularFile(fixture));
        byte[] before = Files.readAllBytes(fixture);
        YamlConfiguration runtime = YamlConfiguration.loadConfiguration(
                fixture.toFile());

        ShotzokFreeKeysPlugin.validateConfig(runtime);

        assertTrue(java.util.Arrays.equals(before, Files.readAllBytes(fixture)));
    }

    private YamlConfiguration resource(String name) throws Exception {
        try (InputStream stream = getClass().getClassLoader().getResourceAsStream(name)) {
            if (stream == null) {
                throw new IllegalStateException("Missing test resource: " + name);
            }
            return YamlConfiguration.loadConfiguration(
                    new InputStreamReader(stream, StandardCharsets.UTF_8));
        }
    }
}
