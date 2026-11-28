package com.shotzok.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class EventConfigPolicyTest {
    @Test
    void migrationsAddTournamentSurfaceOnceAndPreserveOwnerValues()
            throws Exception {
        YamlConfiguration defaults = resource();
        YamlConfiguration legacy = resource();
        legacy.set("config-version", null);
        legacy.set("menus.tournament-builder", null);
        legacy.set("messages.tournament-created", null);
        legacy.set("messages.no-active-tournament", null);
        legacy.set("messages.tournament-not-eligible",
                "&dOwner tournament denial");

        EventConfigPolicy.migrate(legacy, defaults);

        assertEquals(4, legacy.getInt("config-version"));
        assertEquals("MACE", legacy.getString(
                "menus.tournament-builder.stage-3.material"));
        assertEquals(defaults.getString("messages.tournament-created"),
                legacy.getString("messages.tournament-created"));
        assertEquals(defaults.getString("messages.no-active-tournament"),
                legacy.getString("messages.no-active-tournament"));
        assertEquals("&dOwner tournament denial",
                legacy.getString("messages.tournament-not-eligible"));

        legacy.set("menus.tournament-builder", null);
        EventConfigPolicy.migrate(legacy, defaults);

        assertFalse(legacy.contains("menus.tournament-builder"));
        assertTrue(legacy.contains("menus.tournament-control"));
    }

    @Test
    void versionTwoReplacesOnlyTheShippedStaffInstruction() throws Exception {
        YamlConfiguration defaults = resource();
        YamlConfiguration versionOne = resource();
        versionOne.set("config-version", 1);
        versionOne.set("messages.broadcast-tournament-stage-complete",
                "&6Tournament stage &f%completed_stage% &6finished. Stage "
                        + "&f%stage%&6, %event%, is ready for staff to start.");

        EventConfigPolicy.migrate(versionOne, defaults);

        assertEquals(4, versionOne.getInt("config-version"));
        assertEquals(defaults.getString(
                        "messages.broadcast-tournament-stage-complete"),
                versionOne.getString(
                        "messages.broadcast-tournament-stage-complete"));

        YamlConfiguration customized = resource();
        customized.set("config-version", 1);
        customized.set("messages.broadcast-tournament-stage-complete",
                "&dOwner round message");

        EventConfigPolicy.migrate(customized, defaults);

        assertEquals(4, customized.getInt("config-version"));
        assertEquals("&dOwner round message", customized.getString(
                "messages.broadcast-tournament-stage-complete"));
    }

    @Test
    void versionThreeAddsOnlyMissingSpectatorMessagesAndExactUsage()
            throws Exception {
        YamlConfiguration defaults = resource();
        YamlConfiguration versionTwo = resource();
        versionTwo.set("config-version", 2);
        versionTwo.set("messages.spectating", null);
        versionTwo.set("messages.spectate-left", "&dOwner return message");
        versionTwo.set("messages.usage",
                "&cUsage: /event [leave|status] or /event admin");

        EventConfigPolicy.migrate(versionTwo, defaults);

        assertEquals(4, versionTwo.getInt("config-version"));
        assertEquals(defaults.getString("messages.spectating"),
                versionTwo.getString("messages.spectating"));
        assertEquals("&dOwner return message",
                versionTwo.getString("messages.spectate-left"));
        assertEquals(defaults.getString("messages.usage"),
                versionTwo.getString("messages.usage"));

        versionTwo.set("messages.spectating", null);
        EventConfigPolicy.migrate(versionTwo, defaults);
        assertFalse(versionTwo.contains("messages.spectating"));
    }

    @Test
    void versionFourAddsFinalSeriesLeavesWithoutRestoringDeletedMenus()
            throws Exception {
        YamlConfiguration defaults = resource();
        YamlConfiguration versionThree = resource();
        versionThree.set("config-version", 3);
        versionThree.set("menus.tournament-builder.first-to", null);
        versionThree.set("messages.broadcast-tournament-final-rematch", null);
        versionThree.set("messages.broadcast-tournament-final-point",
                "&dOwner score message");

        EventConfigPolicy.migrate(versionThree, defaults);

        assertEquals(4, versionThree.getInt("config-version"));
        assertEquals(20, versionThree.getInt(
                "menus.tournament-builder.first-to.slot"));
        assertEquals(defaults.getString(
                        "messages.broadcast-tournament-final-rematch"),
                versionThree.getString(
                        "messages.broadcast-tournament-final-rematch"));
        assertEquals("&dOwner score message", versionThree.getString(
                "messages.broadcast-tournament-final-point"));

        YamlConfiguration deletedBuilder = resource();
        deletedBuilder.set("config-version", 3);
        deletedBuilder.set("menus.tournament-builder", null);
        EventConfigPolicy.migrate(deletedBuilder, defaults);
        assertFalse(deletedBuilder.contains("menus.tournament-builder"));
    }

    private static YamlConfiguration resource() throws Exception {
        try (InputStream stream = EventConfigPolicyTest.class
                .getClassLoader().getResourceAsStream("events.yml")) {
            if (stream == null) {
                throw new IllegalStateException("events.yml missing");
            }
            return YamlConfiguration.loadConfiguration(
                    new InputStreamReader(stream, StandardCharsets.UTF_8));
        }
    }
}
