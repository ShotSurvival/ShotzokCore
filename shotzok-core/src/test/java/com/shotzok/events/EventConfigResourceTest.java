package com.shotzok.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class EventConfigResourceTest {
    @Test
    void bundledConfigContainsUsableThemesAndGuiPrompts() throws Exception {
        try (InputStream stream = getClass().getClassLoader().getResourceAsStream("events.yml")) {
            assertNotNull(stream);
            YamlConfiguration config = YamlConfiguration.loadConfiguration(
                    new InputStreamReader(stream, StandardCharsets.UTF_8));

            assertEquals("plains", config.getString("defaults.theme"));
            assertTrue(config.getMapList("world-themes.plains.layers").size() >= 4);
            assertTrue(config.getMapList("world-themes.desert.layers").size() >= 4);
            assertTrue(config.getMapList("world-themes.snow.layers").size() >= 4);
            assertTrue(config.contains("messages.prompt-disconnect-grace"));
            assertTrue(config.contains("menus.kit-editor.equipment-help"));
            assertTrue(config.contains("menus.preset-actions.publish"));
            assertTrue(config.contains("messages.broadcast-open"));
            assertTrue(config.contains("messages.inventory-swap-failed"));
            assertTrue(config.contains("messages.inventory-restore-failed"));
            assertTrue(config.contains("messages.broadcast-live"));
            assertTrue(config.contains("messages.broadcast-winner"));
            assertEquals(10, config.getInt("live.countdown-seconds"));
            assertEquals(List.of("event"), config.getStringList("pre-game.allowed-commands"));
            assertEquals(List.of("event"), config.getStringList("live.allowed-commands"));
            assertEquals(4, config.getInt("config-version"));
            assertTrue(config.contains("messages.spectating"));
            assertTrue(config.contains("messages.spectate-teleport-blocked"));
            assertTrue(config.contains("menus.admin.tournament"));
            assertTrue(config.contains("menus.tournament-builder.stage-3"));
            assertEquals(20, config.getInt(
                    "menus.tournament-builder.first-to.slot"));
            assertTrue(config.contains(
                    "messages.broadcast-tournament-final-rematch"));
            assertTrue(config.contains("menus.tournament-control.start-stage"));
            assertTrue(config.contains("messages.broadcast-tournament-champion"));
            assertEquals(
                    "&6Round %completed_round% is finished. Round %round% will start soon.",
                    config.getString("messages.broadcast-tournament-stage-complete"));
        }
    }

    @Test
    void spectatingRequiresItsDedicatedPermission() throws Exception {
        try (InputStream stream = getClass().getClassLoader()
                .getResourceAsStream("paper-plugin.yml")) {
            assertNotNull(stream);
            YamlConfiguration descriptor = YamlConfiguration.loadConfiguration(
                    new InputStreamReader(stream, StandardCharsets.UTF_8));
            assertEquals("op", descriptor.getString(
                    "permissions.shotzokcore.event.spectate.default"));
        }
    }
}
