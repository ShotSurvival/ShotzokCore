package com.shotzok.events;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import com.shotzok.economy.sell.PlayerDataDurabilityVerifier;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EventRecoveryRegressionTest {
    @BeforeAll static void bootstrap() { PaperRegistryTestBootstrap.install(); }
    @TempDir Path directory;

    @Test void rejoinPreservesTheOriginalSnapshotBeforeDelayedLoginRecovery() throws Exception {
        Fixture f = new Fixture(directory);
        ActiveEvent active = new ActiveEvent(new EventPreset("audit", "Audit", "plains", 1L,
                100, 10, 60, 5, 10, "kit", 2, 50, 1, 300,
                false, true, true, 60, DisconnectPolicy.ELIMINATE, List.of()),
                "shotzok_event_audit", EventPhase.JOINING, 100L, Long.MAX_VALUE);
        set(f.manager, "active", active);
        f.manager.join(f.player);
        assertSame(f.snapshot, map(f.manager, "snapshots").get(f.id));
        assertFalse(active.isParticipant(f.id));
        verifyNoInteractions(f.snapshot, f.store);
        verify(f.module).message(f.player, "event-transition-busy", Map.of());
    }

    @Test void saveWithoutReadbackKeepsRecoveryAndRetryNeverRestoresTwice() throws Exception {
        Fixture f = new Fixture(directory);
        try (var bukkit = mockStatic(Bukkit.class)) {
            f.bind(bukkit);
            CompletableFuture<Boolean> first = f.restore();
            assertFalse(first.isDone());
            assertTrue(f.manager.ownsInventory(f.id));
            verify(f.snapshot).restore(f.player);
            f.proof.complete(new PlayerDataDurabilityVerifier.Result(PlayerDataDurabilityVerifier.Status.UNAVAILABLE, "disk"));
            assertFalse(first.join());
            assertSame(f.snapshot, map(f.manager, "snapshots").get(f.id));
            assertTrue(map(f.manager, "returns").containsKey(f.id));
            f.proof = CompletableFuture.completedFuture(verified());
            assertTrue(f.restore().join());
            verify(f.snapshot, times(1)).restore(f.player);
            assertFalse(f.manager.ownsInventory(f.id));
            assertFalse(f.marker.isEmpty(), "Keep the old receipt until a later unique restoration replaces it");
        }
    }

    @Test void failedRuntimeFinalizationRetainsBothSnapshotAndReceipt() throws Exception {
        Fixture f = new Fixture(directory);
        doNothing().doThrow(new java.io.IOException("runtime disk failure")).doNothing()
                .when(f.store).save(any(), anyMap(), anyMap(), anyMap(), anyMap(), anyMap());
        f.proof = CompletableFuture.completedFuture(verified());
        try (var bukkit = mockStatic(Bukkit.class)) {
            f.bind(bukkit);
            assertFalse(f.restore().join());
            assertSame(f.snapshot, map(f.manager, "snapshots").get(f.id));
            assertTrue(map(f.manager, "restoreIds").containsKey(f.id));
            assertTrue(f.restore().join());
            verify(f.snapshot, times(1)).restore(f.player);
            assertFalse(f.manager.ownsInventory(f.id));
        }
    }

    @Test void failedIntentWriteNeverChangesInventory() throws Exception {
        Fixture f = new Fixture(directory);
        doThrow(new java.io.IOException("intent disk failure"))
                .when(f.store).save(any(), anyMap(), anyMap(), anyMap(), anyMap(), anyMap());
        try (var bukkit = mockStatic(Bukkit.class)) {
            f.bind(bukkit);
            assertFalse(f.restore().join());
            verifyNoInteractions(f.snapshot, f.verifier);
            verify(f.player, never()).saveData();
            assertTrue(f.manager.ownsInventory(f.id));
        }
    }

    @Test void restartWithMatchingReceiptCompletesWithoutReplayingSnapshot() throws Exception {
        Fixture f = new Fixture(directory);
        try (var bukkit = mockStatic(Bukkit.class)) {
            f.bind(bukkit);
            f.restore();
            // A restart retains the persisted intent, original snapshot and the saved player receipt.
            EventManager restarted = new EventManager(f.module);
            set(restarted, "runtimeStore", f.store);
            set(restarted, "verifier", f.verifier);
            map(restarted, "snapshots").putAll(map(f.manager, "snapshots"));
            map(restarted, "returns").putAll(map(f.manager, "returns"));
            map(restarted, "restoreIds").putAll(map(f.manager, "restoreIds"));
            f.proof = CompletableFuture.completedFuture(verified());
            assertTrue(restore(restarted, f.player).join());
            verify(f.snapshot, times(1)).restore(f.player);
            assertFalse(restarted.ownsInventory(f.id));
        }
    }

    @Test void departedPlayerCannotFinalizeTheReplacementConnectionsRecovery() throws Exception {
        Fixture f = new Fixture(directory);
        try (var bukkit = mockStatic(Bukkit.class)) {
            f.bind(bukkit);
            CompletableFuture<Boolean> first = f.restore();
            bukkit.when(() -> Bukkit.getPlayer(f.id)).thenReturn(mock(Player.class));
            f.proof.complete(verified());
            assertFalse(first.join());
            assertSame(f.snapshot, map(f.manager, "snapshots").get(f.id));
            assertTrue(f.manager.ownsInventory(f.id));
        }
    }

    @Test void quitDetachesASlowReadbackSoReconnectCanRetryImmediately() throws Exception {
        Fixture f = new Fixture(directory);
        try (var bukkit = mockStatic(Bukkit.class)) {
            f.bind(bukkit);
            CompletableFuture<Boolean> original = f.restore();
            var oldProof = f.proof;
            var quit = mock(org.bukkit.event.player.PlayerQuitEvent.class);
            when(quit.getPlayer()).thenReturn(f.player);
            f.manager.onQuit(quit);
            assertFalse(original.join());
            f.proof = new CompletableFuture<>();
            CompletableFuture<Boolean> retry = f.restore();
            oldProof.complete(verified());
            assertFalse(retry.isDone());
            assertTrue(f.manager.ownsInventory(f.id));
            f.proof.complete(verified());
            assertTrue(retry.join());
            verify(f.snapshot, times(1)).restore(f.player);
        }
    }

    private static PlayerDataDurabilityVerifier.Result verified() {
        return new PlayerDataDurabilityVerifier.Result(PlayerDataDurabilityVerifier.Status.VERIFIED, "");
    }

    private static final class Fixture {
        final UUID id = UUID.randomUUID();
        final ShotzokEventsPlugin module = mock(ShotzokEventsPlugin.class);
        final EventRuntimeStore store = mock(EventRuntimeStore.class);
        final EventPlayerSnapshot snapshot = mock(EventPlayerSnapshot.class);
        final PlayerDataDurabilityVerifier verifier = mock(PlayerDataDurabilityVerifier.class);
        final Player player = mock(Player.class);
        final Map<NamespacedKey, Object> marker = new HashMap<>();
        final EventManager manager;
        CompletableFuture<PlayerDataDurabilityVerifier.Result> proof = new CompletableFuture<>();

        Fixture(Path directory) throws Exception {
            ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
            when(plugin.getDataFolder()).thenReturn(directory.toFile());
            when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
            when(plugin.isEnabled()).thenReturn(true);
            when(module.plugin()).thenReturn(plugin);
            when(module.config()).thenReturn(new YamlConfiguration());
            manager = new EventManager(module);
            set(manager, "runtimeStore", store);
            set(manager, "verifier", verifier);
            map(manager, "snapshots").put(id, snapshot);
            map(manager, "returns").put(id, new EventReturnLocation("world", 0, 65, 0, 0, 0));
            when(player.getUniqueId()).thenReturn(id);
            when(player.isOnline()).thenReturn(true);
            PersistentDataContainer data = mock(PersistentDataContainer.class);
            when(player.getPersistentDataContainer()).thenReturn(data);
            doAnswer(call -> { marker.put(call.getArgument(0), call.getArgument(2)); return null; })
                    .when(data).set(any(NamespacedKey.class), eq(PersistentDataType.STRING), anyString());
            doAnswer(call -> { marker.put(call.getArgument(0), call.getArgument(2)); return null; })
                    .when(data).set(any(NamespacedKey.class), eq(PersistentDataType.BYTE_ARRAY), any(byte[].class));
            when(data.get(any(NamespacedKey.class), eq(PersistentDataType.STRING)))
                    .thenAnswer(call -> marker.get(call.getArgument(0)));
            when(data.get(any(NamespacedKey.class), eq(PersistentDataType.BYTE_ARRAY)))
                    .thenAnswer(call -> marker.get(call.getArgument(0)));
            when(verifier.verify(eq(id), any())).thenAnswer(call -> proof);
        }
        void bind(org.mockito.MockedStatic<Bukkit> bukkit) {
            bukkit.when(() -> Bukkit.getPlayer(id)).thenReturn(player);
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
        }
        CompletableFuture<Boolean> restore() throws Exception { return EventRecoveryRegressionTest.restore(manager, player); }
    }

    @SuppressWarnings("unchecked")
    private static CompletableFuture<Boolean> restore(EventManager manager, Player player) throws Exception {
        var method = EventManager.class.getDeclaredMethod("restoreSnapshotAndClear", Player.class);
        method.setAccessible(true);
        return (CompletableFuture<Boolean>) method.invoke(manager, player);
    }
    @SuppressWarnings("unchecked") private static Map<UUID, Object> map(Object object, String name) throws Exception {
        Field field = object.getClass().getDeclaredField(name); field.setAccessible(true);
        return (Map<UUID, Object>) field.get(object);
    }
    private static void set(Object object, String name, Object value) throws Exception {
        Field field = object.getClass().getDeclaredField(name); field.setAccessible(true); field.set(object, value);
    }
}
