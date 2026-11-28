package com.shotzok.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.GameMode;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EventRuntimeStoreTest {
    @TempDir
    File temporaryFolder;

    @Test
    void roundTripsActiveWorldAndReturnLocations() throws Exception {
        EventRuntimeStore store = new EventRuntimeStore(temporaryFolder, Logger.getAnonymousLogger());
        ActiveEvent active = new ActiveEvent(preset(), "shotzok_event_test_1", EventPhase.JOINING,
                100L, 200L);
        UUID player = UUID.randomUUID();
        active.addParticipant(player);
        EventReturnLocation location = new EventReturnLocation("world", 1.5D, 65D, -3D, 90F, 10F);
        EventPlayerSnapshot snapshot = new EventPlayerSnapshot(
                new ItemStack[36],
                new ItemStack[4],
                null,
                new ItemStack[27],
                5,
                new EventPlayerSnapshot.CombatState(
                        7.5D, 8, 2.5F, 1.5F, 0.4F, 12, 345,
                        GameMode.CREATIVE, true, true, 40, List.of()));
        UUID spectator = UUID.randomUUID();
        EventReturnLocation spectatorReturn = new EventReturnLocation(
                "world", 8D, 70D, 4D, 45F, 5F);
        EventSpectatorSession spectatorSession = new EventSpectatorSession(
                "shotzok_event_test_1",
                spectatorReturn,
                GameMode.ADVENTURE,
                true,
                false);

        UUID restoreId = UUID.randomUUID();
        store.save(
                active,
                Map.of(player, location),
                Map.of(player, snapshot),
                Map.of(spectator, spectatorSession), Map.of(player, restoreId));

        EventRuntimeStore.RecoveryState loaded =
                new EventRuntimeStore(temporaryFolder, Logger.getAnonymousLogger()).load();
        assertEquals("shotzok_event_test_1", loaded.staleWorldName());
        assertEquals(location, loaded.returns().get(player));
        assertEquals(restoreId, loaded.restoreIds().get(player));
        EventPlayerSnapshot loadedSnapshot = loaded.snapshots().get(player);
        assertEquals(36, loadedSnapshot.storage().length);
        assertEquals(4, loadedSnapshot.armor().length);
        assertEquals(27, loadedSnapshot.enderChest().length);
        assertNull(loadedSnapshot.offhand());
        assertEquals(5, loadedSnapshot.heldItemSlot());
        EventPlayerSnapshot.CombatState state = loadedSnapshot.combatState();
        assertEquals(7.5D, state.health());
        assertEquals(8, state.foodLevel());
        assertEquals(12, state.level());
        assertEquals(345, state.totalExperience());
        assertEquals(GameMode.CREATIVE, state.gameMode());
        assertTrue(state.allowFlight());
        assertTrue(state.flying());
        assertEquals(40, state.fireTicks());
        assertEquals(spectatorSession, loaded.spectators().get(spectator));
    }

    @Test
    void malformedRuntimeDataIsNeverOverwritten() throws Exception {
        File file = new File(temporaryFolder, "data/events/runtime.yml");
        Files.createDirectories(file.getParentFile().toPath());
        Files.writeString(file.toPath(), "active: [broken");
        EventRuntimeStore store = new EventRuntimeStore(temporaryFolder, Logger.getAnonymousLogger());
        store.load();

        assertThrows(java.io.IOException.class,
                () -> store.save(null, Map.of(), Map.of(), Map.of()));
        assertEquals("active: [broken", Files.readString(file.toPath()));
    }

    private EventPreset preset() {
        return new EventPreset("test", "Test", "plains", 1L,
                500, 25, 120, 25, 30, "starter",
                2, 50, 1, 300, false, true, true,
                60, DisconnectPolicy.ELIMINATE, List.of());
    }
}
