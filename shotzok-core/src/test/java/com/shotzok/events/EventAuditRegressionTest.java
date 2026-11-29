package com.shotzok.events;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import com.shotzok.economy.sell.PlayerDataDurabilityVerifier;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityPortalEvent;
import org.bukkit.event.entity.EntityTeleportEvent;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerInteractAtEntityEvent;
import org.bukkit.event.world.PortalCreateEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.util.Vector;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;

/** Regressions for the 2026-09 events/double-jump audit. */
class EventAuditRegressionTest {
    @BeforeAll static void bootstrap() { PaperRegistryTestBootstrap.install(); }
    @TempDir Path directory;

    // --- Finding 1: Double Jump flight must never be captured as restorable flight.

    @Test void doubleJumpFlightIsCapturedAsNoFlight() {
        Player player = snapshotPlayer(true, true);
        EventPlayerSnapshot snapshot = EventPlayerSnapshot.capture(
                player, EventPlayerSnapshot.FlightState.of(player, true));
        assertFalse(snapshot.combatState().allowFlight());
        assertFalse(snapshot.combatState().flying());

        EventSpectatorSession session = EventSpectatorSession.capture(
                player, "shotzok_event_x", new EventReturnLocation("world", 0, 64, 0, 0, 0),
                EventPlayerSnapshot.FlightState.of(player, true));
        assertFalse(session.allowFlight());
        assertFalse(session.flying());
    }

    @Test void otherFlightSourcesAreStillRestored() {
        Player player = snapshotPlayer(true, true);
        EventPlayerSnapshot snapshot = EventPlayerSnapshot.capture(
                player, EventPlayerSnapshot.FlightState.of(player, false));
        assertTrue(snapshot.combatState().allowFlight());
        assertTrue(snapshot.combatState().flying());
    }

    @Test void managerAsksDoubleJumpWhetherFlightIsTemporary() throws Exception {
        Fixture f = new Fixture(directory);
        when(f.player.getAllowFlight()).thenReturn(true);
        when(f.player.isFlying()).thenReturn(true);
        when(f.module.plugin().doubleJumpGrantedFlight(f.id)).thenReturn(true);
        Method method = EventManager.class.getDeclaredMethod("restorableFlight", Player.class);
        method.setAccessible(true);
        assertEquals(EventPlayerSnapshot.FlightState.NONE, method.invoke(f.manager, f.player));
        when(f.module.plugin().doubleJumpGrantedFlight(f.id)).thenReturn(false);
        assertEquals(new EventPlayerSnapshot.FlightState(true, true), method.invoke(f.manager, f.player));
    }

    // --- Finding 2: nothing leaves an event world through a portal.

    @Test void portalsAndCrossWorldEntityTeleportsAreBlockedInEventWorlds() {
        Fixture f = new Fixture(directory);
        World event = world("shotzok_event_portal");
        World survival = world("world");

        PortalCreateEvent create = new PortalCreateEvent(List.of(), event, null, PortalCreateEvent.CreateReason.FIRE);
        f.manager.onPortalCreate(create);
        assertTrue(create.isCancelled());
        PortalCreateEvent outside = new PortalCreateEvent(List.of(), survival, null, PortalCreateEvent.CreateReason.FIRE);
        f.manager.onPortalCreate(outside);
        assertFalse(outside.isCancelled());

        Item item = mock(Item.class);
        EntityPortalEvent portal = new EntityPortalEvent(item,
                new Location(event, 0, 64, 0), new Location(survival, 0, 64, 0));
        f.manager.onEntityPortal(portal);
        assertTrue(portal.isCancelled());

        EntityTeleportEvent gateway = new EntityTeleportEvent(item,
                new Location(event, 0, 64, 0), new Location(survival, 0, 64, 0));
        f.manager.onEntityTeleport(gateway);
        assertTrue(gateway.isCancelled());

        EntityTeleportEvent sameWorld = new EntityTeleportEvent(item,
                new Location(event, 0, 64, 0), new Location(event, 5, 64, 5));
        f.manager.onEntityTeleport(sameWorld);
        assertFalse(sameWorld.isCancelled());

        EntityTeleportEvent unrelated = new EntityTeleportEvent(item,
                new Location(survival, 0, 64, 0), new Location(world("world_nether"), 0, 64, 0));
        f.manager.onEntityTeleport(unrelated);
        assertFalse(unrelated.isCancelled());
    }

    // --- Finding 3: winner commands wait for the verified restore, and pay once.

    @Test void winnerCommandsRunOnlyAfterTheVerifiedRestoreAndOnlyOnce() throws Exception {
        Fixture f = new Fixture(directory);
        f.setActive(List.of("give %player% diamond 1"));
        List<String> log = new ArrayList<>();
        doAnswer(call -> { log.add("restore"); return null; }).when(f.snapshot).restore(f.player);
        doAnswer(call -> {
            log.add("save:" + ((Map<?, ?>) call.getArgument(5)).size());
            return null;
        }).when(f.store).save(any(), anyMap(), anyMap(), anyMap(), anyMap(), anyMap());
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            f.bind(bukkit);
            bukkit.when(() -> Bukkit.dispatchCommand(any(), anyString()))
                    .thenAnswer(call -> log.add("dispatch:" + call.getArgument(1)));
            invoke(f.manager, "rewardWinner", new Class<?>[] {UUID.class, int.class}, f.id, 1);
            bukkit.verify(() -> Bukkit.dispatchCommand(any(), anyString()), never());
            assertEquals(1, map(f.manager, "pendingRewards").size());

            CompletableFuture<Boolean> restore = f.restore();
            bukkit.verify(() -> Bukkit.dispatchCommand(any(), anyString()), never());
            f.proof.complete(verified());
            assertTrue(restore.join());

            int restored = log.indexOf("restore");
            int dispatched = log.indexOf("dispatch:give Winner diamond 1");
            int removalSaved = log.lastIndexOf("save:0");
            assertTrue(restored >= 0 && restored < dispatched, log.toString());
            assertTrue(removalSaved > restored && removalSaved < dispatched,
                    "the reward is durably removed before it is paid: " + log);
            bukkit.verify(() -> Bukkit.dispatchCommand(f.console, "give Winner diamond 1"), times(1));
            assertTrue(map(f.manager, "pendingRewards").isEmpty());

            invoke(f.manager, "dispatchPendingRewards", new Class<?>[] {Player.class}, f.player);
            bukkit.verify(() -> Bukkit.dispatchCommand(any(), anyString()), times(1));
        }
    }

    @Test void heldRestoreKeepsTheRewardQueued() throws Exception {
        Fixture f = new Fixture(directory);
        f.setActive(List.of("give %player% diamond 1"));
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            f.bind(bukkit);
            invoke(f.manager, "rewardWinner", new Class<?>[] {UUID.class, int.class}, f.id, 1);
            CompletableFuture<Boolean> restore = f.restore();
            f.proof.complete(new PlayerDataDurabilityVerifier.Result(
                    PlayerDataDurabilityVerifier.Status.UNAVAILABLE, "disk"));
            assertFalse(restore.join());
            bukkit.verify(() -> Bukkit.dispatchCommand(any(), anyString()), never());
            assertEquals(1, map(f.manager, "pendingRewards").size());
        }
    }

    @Test void rewardIsNotDispatchedWhenItsRemovalCannotBePersisted() throws Exception {
        Fixture f = new Fixture(directory);
        map(f.manager, "snapshots").clear();
        map(f.manager, "returns").clear();
        PendingEventReward reward = new PendingEventReward(
                UUID.randomUUID(), f.id, "Winner", "Audit", 1, List.of("give Winner diamond 1"));
        map(f.manager, "pendingRewards").put(reward.id(), reward);
        doThrow(new java.io.IOException("disk")).when(f.store)
                .save(any(), anyMap(), anyMap(), anyMap(), anyMap(), anyMap());
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            f.bind(bukkit);
            invoke(f.manager, "dispatchPendingRewards", new Class<?>[] {Player.class}, f.player);
            bukkit.verify(() -> Bukkit.dispatchCommand(any(), anyString()), never());
            assertSame(reward, map(f.manager, "pendingRewards").get(reward.id()));
        }
    }

    @Test void pendingRewardsSurviveARestart(@TempDir File folder) throws Exception {
        EventRuntimeStore store = new EventRuntimeStore(folder, Logger.getAnonymousLogger());
        PendingEventReward reward = new PendingEventReward(
                UUID.randomUUID(), UUID.randomUUID(), "Winner", "Audit", 2, List.of("say one", "say two"));
        store.save(null, Map.of(), Map.of(), Map.of(), Map.of(), Map.of(reward.id(), reward));
        EventRuntimeStore.RecoveryState loaded =
                new EventRuntimeStore(folder, Logger.getAnonymousLogger()).load();
        assertEquals(reward, loaded.pendingRewards().get(reward.id()));
    }

    // --- Finding 4: tournament stages use the tournament minimum while READY.

    @Test void readyTournamentStageUsesTournamentMinimum() throws Exception {
        Fixture f = new Fixture(directory);
        ActiveEvent active = new ActiveEvent(preset(10, List.of()), "shotzok_event_ready",
                EventPhase.READY, 100L, 200L);
        active.addParticipant(f.id);
        active.addParticipant(UUID.randomUUID());
        set(f.manager, "active", active);
        set(f.manager, "tournamentContext", new TournamentEventContext(
                UUID.randomUUID(), 3, Set.copyOf(active.participants()), false));
        set(f.manager, "readyEndsAtMillis", System.currentTimeMillis() + 60_000L);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            f.bind(bukkit);
            invoke(f.manager, "tickReady", new Class<?>[0]);
        }
        assertFalse((Boolean) get(f.manager, "stopRequested"),
                "a two-player final must not be cancelled by the preset's own minimum");
    }

    // --- Finding 5: a participant stuck on the death screen cannot hold a stop forever.

    @Test void stuckDeadParticipantIsForceRespawned() throws Exception {
        Fixture f = new Fixture(directory);
        map(f.manager, "pendingRespawns").put(f.id, 3);
        transitions(f.manager).add(f.id);
        when(f.player.isDead()).thenReturn(true);
        Player.Spigot spigot = mock(Player.Spigot.class);
        when(f.player.spigot()).thenReturn(spigot);
        doAnswer(call -> { map(f.manager, "pendingRespawns").remove(f.id); return null; })
                .when(spigot).respawn();
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            f.bind(bukkit);
            invoke(f.manager, "forcePendingRespawn", new Class<?>[] {UUID.class}, f.id);
        }
        verify(spigot).respawn();
    }

    @Test void offlineStuckParticipantNoLongerBlocksTheStop() throws Exception {
        Fixture f = new Fixture(directory);
        map(f.manager, "pendingRespawns").put(f.id, 3);
        transitions(f.manager).add(f.id);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getPlayer(f.id)).thenReturn(null);
            invoke(f.manager, "forcePendingRespawn", new Class<?>[] {UUID.class}, f.id);
        }
        assertTrue(transitions(f.manager).isEmpty());
        assertTrue(map(f.manager, "pendingRespawns").isEmpty());
    }

    // --- Finding 6: armor stands are guarded like every other entity interaction.

    @Test void protectedParticipantCannotUseArmorStands() {
        Fixture f = new Fixture(directory);
        ArmorStand stand = mock(ArmorStand.class);
        PlayerInteractAtEntityEvent at = new PlayerInteractAtEntityEvent(
                f.player, stand, new Vector(), EquipmentSlot.HAND);
        f.manager.onInteractAtEntity(at);
        assertTrue(at.isCancelled());
        PlayerArmorStandManipulateEvent manipulate = new PlayerArmorStandManipulateEvent(
                // Real ItemStacks need a running server on Paper 26.x; the guard only reads the event.
                f.player, stand, mock(ItemStack.class),
                mock(ItemStack.class), EquipmentSlot.HEAD, EquipmentSlot.HAND);
        f.manager.onArmorStandManipulate(manipulate);
        assertTrue(manipulate.isCancelled());
    }

    // --- helpers

    private static Player snapshotPlayer(boolean allowFlight, boolean flying) {
        Player player = mock(Player.class);
        PlayerInventory inventory = mock(PlayerInventory.class);
        when(inventory.getStorageContents()).thenReturn(new ItemStack[36]);
        when(inventory.getArmorContents()).thenReturn(new ItemStack[4]);
        when(player.getInventory()).thenReturn(inventory);
        org.bukkit.inventory.Inventory ender = mock(org.bukkit.inventory.Inventory.class);
        when(ender.getContents()).thenReturn(new ItemStack[27]);
        when(player.getEnderChest()).thenReturn(ender);
        when(player.getGameMode()).thenReturn(GameMode.SURVIVAL);
        when(player.getAllowFlight()).thenReturn(allowFlight);
        when(player.isFlying()).thenReturn(flying);
        when(player.getHealth()).thenReturn(20D);
        return player;
    }

    private static World world(String name) {
        World world = mock(World.class);
        when(world.getName()).thenReturn(name);
        return world;
    }

    private static EventPreset preset(int minimumPlayers, List<String> winnerCommands) {
        return new EventPreset("audit", "Audit", "plains", 1L,
                100, 10, 60, 5, 10, "kit", minimumPlayers, 50, 1, 300,
                false, true, true, 60, DisconnectPolicy.ELIMINATE, winnerCommands);
    }

    private static PlayerDataDurabilityVerifier.Result verified() {
        return new PlayerDataDurabilityVerifier.Result(PlayerDataDurabilityVerifier.Status.VERIFIED, "");
    }

    private static final class Fixture {
        final UUID id = UUID.randomUUID();
        final ShotzokEventsPlugin module = mock(ShotzokEventsPlugin.class);
        final ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        final EventRuntimeStore store = mock(EventRuntimeStore.class);
        final EventPlayerSnapshot snapshot = mock(EventPlayerSnapshot.class);
        final PlayerDataDurabilityVerifier verifier = mock(PlayerDataDurabilityVerifier.class);
        final Player player = mock(Player.class);
        final ConsoleCommandSender console = mock(ConsoleCommandSender.class);
        final BukkitScheduler scheduler = mock(BukkitScheduler.class);
        final EventManager manager;
        CompletableFuture<PlayerDataDurabilityVerifier.Result> proof = new CompletableFuture<>();

        Fixture(Path directory) {
            try {
                when(plugin.getDataFolder()).thenReturn(directory.toFile());
                when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
                when(plugin.isEnabled()).thenReturn(true);
                when(module.plugin()).thenReturn(plugin);
                when(module.config()).thenReturn(new YamlConfiguration());
                when(module.replace(anyString(), anyMap())).thenCallRealMethod();
                manager = new EventManager(module);
                set(manager, "runtimeStore", store);
                set(manager, "verifier", verifier);
                map(manager, "snapshots").put(id, snapshot);
                map(manager, "returns").put(id, new EventReturnLocation("world", 0, 65, 0, 0, 0));
                when(player.getUniqueId()).thenReturn(id);
                when(player.getName()).thenReturn("Winner");
                when(player.isOnline()).thenReturn(true);
                PersistentDataContainer data = mock(PersistentDataContainer.class);
                when(player.getPersistentDataContainer()).thenReturn(data);
                Map<Object, Object> marker = new HashMap<>();
                doAnswer(call -> { marker.put(call.getArgument(0), call.getArgument(2)); return null; })
                        .when(data).set(any(), eq(PersistentDataType.STRING), anyString());
                doAnswer(call -> { marker.put(call.getArgument(0), call.getArgument(2)); return null; })
                        .when(data).set(any(), eq(PersistentDataType.BYTE_ARRAY), any(byte[].class));
                when(data.get(any(), eq(PersistentDataType.STRING))).thenAnswer(call -> marker.get(call.getArgument(0)));
                when(data.get(any(), eq(PersistentDataType.BYTE_ARRAY))).thenAnswer(call -> marker.get(call.getArgument(0)));
                when(verifier.verify(eq(id), any())).thenAnswer(call -> proof);
            } catch (Exception exception) {
                throw new IllegalStateException(exception);
            }
        }

        void setActive(List<String> winnerCommands) throws Exception {
            ActiveEvent active = new ActiveEvent(preset(2, winnerCommands), "shotzok_event_audit",
                    EventPhase.FINISHING, 100L, 200L);
            active.addParticipant(id);
            set(manager, "active", active);
        }

        void bind(MockedStatic<Bukkit> bukkit) {
            bukkit.when(() -> Bukkit.getPlayer(id)).thenReturn(player);
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            bukkit.when(Bukkit::getConsoleSender).thenReturn(console);
            bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
        }

        CompletableFuture<Boolean> restore() throws Exception {
            return invoke(manager, "restoreSnapshotAndClear", new Class<?>[] {Player.class}, player);
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> T invoke(Object target, String name, Class<?>[] types, Object... args) throws Exception {
        Method method = EventManager.class.getDeclaredMethod(name, types);
        method.setAccessible(true);
        return (T) method.invoke(target, args);
    }

    @SuppressWarnings("unchecked")
    private static Map<UUID, Object> map(Object object, String name) throws Exception {
        return (Map<UUID, Object>) get(object, name);
    }

    @SuppressWarnings("unchecked")
    private static Set<UUID> transitions(EventManager manager) throws Exception {
        return (Set<UUID>) get(manager, "transitions");
    }

    private static Object get(Object object, String name) throws Exception {
        Field field = EventManager.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(object);
    }

    private static void set(Object object, String name, Object value) throws Exception {
        Field field = EventManager.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(object, value);
    }
}
