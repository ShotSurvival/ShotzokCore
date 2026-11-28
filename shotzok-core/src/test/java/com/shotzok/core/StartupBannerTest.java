package com.shotzok.core;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.nio.file.Path;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StartupBannerTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void bundledBannerIsEnabledAndExposesOnlySafeRuntimePlaceholders() {
        try (var input = StartupBannerTest.class.getClassLoader()
                .getResourceAsStream(StartupBanner.RESOURCE_NAME)) {
            assertTrue(input != null, "startup-banner.yml must be bundled");
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(
                    new InputStreamReader(input, StandardCharsets.UTF_8));

            assertTrue(yaml.getBoolean("enabled", false));
            var lines = StartupBanner.decodeLines(yaml);
            assertFalse(lines.isEmpty());
            assertTrue(lines.stream().anyMatch(line -> line.contains("%version%")));
            assertTrue(lines.stream().anyMatch(line -> line.contains("%boot_ms%")));
            assertTrue(lines.stream().anyMatch(line -> line.contains("VERIFIED")));
            assertTrue(lines.stream().anyMatch(line -> line.contains("BALANCED")));
            assertTrue(lines.stream().anyMatch(line -> line.contains("ONLINE")));
        } catch (Exception exception) {
            throw new AssertionError(exception);
        }
    }

    @Test
    void existingOwnerConfigIsLoadedWithoutDefaultsMerge() throws Exception {
        Files.writeString(
                temporaryDirectory.resolve(StartupBanner.RESOURCE_NAME),
                "enabled: false\nlines:\n  - 'owner line'\n",
                StandardCharsets.UTF_8);
        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        when(plugin.getDataFolder()).thenReturn(temporaryDirectory.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(plugin.getResource(StartupBanner.RESOURCE_NAME)).thenAnswer(ignored ->
                getClass().getClassLoader().getResourceAsStream(
                        StartupBanner.RESOURCE_NAME));

        StartupBanner banner = StartupBanner.load(plugin);

        assertFalse(banner.enabled());
        assertTrue(banner.lines().equals(java.util.List.of("owner line")));
        verify(plugin, never()).saveResource(StartupBanner.RESOURCE_NAME, false);
    }
}
