package com.shotzok.vanish;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.SkullMeta;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class VanishHeadsTest {
    @BeforeAll static void registry() { PaperRegistryTestBootstrap.install(); }

    @Test void onlyOpsAndCurrentlyVanishedStaffSeeHeadsAndNeverTheirOwn() {
        var f = new Fixture();
        Player op = f.player(), staff = f.player(), ordinary = f.player(), permissionOnly = f.player();
        when(op.isOp()).thenReturn(true);
        f.vanished.add(staff.getUniqueId());
        when(staff.hasPermission(ShotzokVanishPlugin.USE_PERMISSION)).thenReturn(true);
        when(permissionOnly.hasPermission(ShotzokVanishPlugin.USE_PERMISSION)).thenReturn(true);
        f.heads.refresh(List.of(f.target, op, staff, ordinary, permissionOnly));
        ItemDisplay head = f.targetDisplay();
        verify(op).showEntity(f.plugin, head);
        verify(staff).showEntity(f.plugin, head);
        verify(f.target, never()).showEntity(f.plugin, head);
        verify(ordinary, never()).showEntity(any(), any());
        verify(permissionOnly, never()).showEntity(any(), any());
        assertTrue(f.heads.blocksTracking(ordinary, head));
        assertFalse(f.heads.blocksTracking(op, head));
        verify(op, never()).showPlayer(any(), any());
        verify(staff, never()).showPlayer(any(), any());
        verify(f.target, never()).setGameMode(any());
        verify(op, never()).setGameMode(any());
        f.heads.close();
    }

    @Test void revocationRemovesExistingViewerBeforeSendingMovement() {
        var f = new Fixture();
        Player op = f.player(), otherOp = f.player();
        when(op.isOp()).thenReturn(true); when(otherOp.isOp()).thenReturn(true);
        var online = List.of(f.target, op, otherOp);
        f.heads.refresh(online); var head = f.displays.getFirst();
        when(op.isOp()).thenReturn(false);
        when(f.target.getEyeLocation()).thenReturn(new Location(f.world, 4, 66.62, 3, 90, 30));
        assertTrue(f.heads.blocksTracking(op, head));
        f.heads.refresh(online);
        var order = inOrder(op, head);
        order.verify(op).hideEntity(f.plugin, head);
        order.verify(head).teleport(any(Location.class));
        verify(otherOp, times(1)).showEntity(f.plugin, head);
        f.heads.close();
    }

    @Test void leavingVanishAndPermissionRevocationBothRemoveNonOpViewer() {
        for (boolean demoted : new boolean[]{true, false}) {
            var f = new Fixture(); Player viewer = f.player(), op = f.player();
            when(viewer.hasPermission(ShotzokVanishPlugin.USE_PERMISSION)).thenReturn(true);
            when(op.isOp()).thenReturn(true); f.vanished.add(viewer.getUniqueId());
            var online = List.of(f.target, viewer, op); f.heads.refresh(online);
            var head = f.targetDisplay();
            if (demoted) when(viewer.hasPermission(ShotzokVanishPlugin.USE_PERMISSION)).thenReturn(false);
            else f.vanished.remove(viewer.getUniqueId());
            f.heads.refresh(online);
            verify(viewer).hideEntity(f.plugin, head);
            assertTrue(f.heads.blocksTracking(viewer, head));
            f.heads.close();
        }
    }

    @Test void reconnectingViewerGetsAFreshGrantAndOtherWorldsNeverSeeTheHead() {
        var f = new Fixture(); Player op = f.player(), foreign = f.player();
        when(op.isOp()).thenReturn(true); when(foreign.isOp()).thenReturn(true);
        when(foreign.getWorld()).thenReturn(mock(World.class));
        f.heads.refresh(List.of(f.target, op, foreign)); var head = f.displays.getFirst();
        verify(foreign, never()).showEntity(any(), any());
        f.heads.removePlayer(op.getUniqueId()); verify(op).hideEntity(f.plugin, head);
        UUID viewerId = op.getUniqueId();
        Player reconnected = f.player(); when(reconnected.getUniqueId()).thenReturn(viewerId);
        when(reconnected.isOp()).thenReturn(true);
        f.heads.refresh(List.of(f.target, reconnected));
        verify(reconnected).showEntity(f.plugin, head);
        f.heads.close();
    }

    @Test void cleanupCoversUnvanishQuitDeathDisabledAndShutdown() {
        for (String exit : List.of("unvanish", "quit", "death", "disabled", "shutdown")) {
            var f = new Fixture(); Player op = f.player(); when(op.isOp()).thenReturn(true);
            var online = List.of(f.target, op); f.heads.refresh(online); var head = f.displays.getFirst();
            switch (exit) {
                case "unvanish" -> f.vanished.clear();
                case "quit" -> when(f.target.isOnline()).thenReturn(false);
                case "death" -> when(f.target.isDead()).thenReturn(true);
                case "disabled" -> f.enabled.set(false);
                case "shutdown" -> f.heads.close();
            }
            if (!exit.equals("shutdown")) f.heads.refresh(online);
            verify(head).remove(); verify(op).hideEntity(f.plugin, head);
            f.heads.close(); verify(head, times(1)).remove();
        }
    }

    @Test void worldChangeReplacesDisplayWithoutForcingAnUnloadedChunk() {
        var f = new Fixture(); Player firstOp = f.player(), nextOp = f.player();
        when(firstOp.isOp()).thenReturn(true); when(nextOp.isOp()).thenReturn(true);
        World destination = mock(World.class); when(nextOp.getWorld()).thenReturn(destination);
        var online = List.of(f.target, firstOp, nextOp);
        f.heads.refresh(online); var old = f.displays.getFirst();
        when(f.target.getWorld()).thenReturn(destination);
        when(f.target.getEyeLocation()).thenReturn(new Location(destination, 100, 80, 100));
        f.heads.refresh(online);
        verify(old).remove(); verify(nextOp, never()).showEntity(any(), any());
        assertEquals(1, f.displays.size());
        when(destination.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);
        f.heads.refresh(online); var replacement = f.displays.getLast();
        verify(nextOp).showEntity(f.plugin, replacement);
        verify(firstOp, never()).showEntity(f.plugin, replacement);
        f.heads.close();
    }

    @Test void followsHeadPositionAndRotationButDoesNotResendStationaryTeleports() {
        var f = new Fixture(); Player op = f.player(); when(op.isOp()).thenReturn(true);
        var online = List.of(f.target, op); f.heads.refresh(online); var head = f.displays.getFirst();
        f.heads.refresh(online); verify(head, never()).teleport(any(Location.class));
        Location crouching = new Location(f.world, 8, 65.27, 12, 45, -30);
        when(f.target.getEyeLocation()).thenAnswer(ignored -> crouching.clone());
        f.heads.refresh(online);
        var location = org.mockito.ArgumentCaptor.forClass(Location.class);
        verify(head).teleport(location.capture());
        assertEquals(65.15, location.getValue().getY(), 0.00001);
        assertEquals(45, location.getValue().getYaw()); assertEquals(-30, location.getValue().getPitch());
        assertEquals(65.27, crouching.getY());
        f.heads.refresh(online); verify(head, times(1)).teleport(any(Location.class));
        f.heads.close();
    }

    @Test void spawnIsPrivateBeforeEnteringWorldAndUsesOnlineSkinWithoutTouchingInventory() {
        var f = new Fixture(); var display = mock(ItemDisplay.class); var skull = mock(SkullMeta.class);
        when(f.target.getPlayerProfile()).thenReturn(mock(com.destroystokyo.paper.profile.PlayerProfile.class));
        when(f.world.spawn(any(Location.class), eq(ItemDisplay.class), any(Consumer.class))).thenAnswer(call -> {
            call.<Consumer<ItemDisplay>>getArgument(2).accept(display);
            verify(display).setVisibleByDefault(false); verify(display).setPersistent(false);
            return display;
        });
        try (var items = mockConstruction(ItemStack.class, (item, context) -> when(item.getItemMeta()).thenReturn(skull))) {
            var real = new VanishHeads(f.plugin, player -> true, () -> true);
            assertSame(display, real.createDisplay(f.target, VanishHeads.position(f.target)));
            verify(skull).setPlayerProfile(f.target.getPlayerProfile());
            verify(display).setItemStack(items.constructed().getFirst());
            verify(display).setTeleportDuration(1); verify(display).setInvulnerable(true);
            verify(f.target, never()).getInventory();
        }
    }

    private static final class Fixture {
        final ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        final World world = mock(World.class);
        final Set<UUID> vanished = new HashSet<>();
        final AtomicBoolean enabled = new AtomicBoolean(true);
        final List<ItemDisplay> displays = new ArrayList<>();
        final java.util.Map<UUID, ItemDisplay> owners = new java.util.HashMap<>();
        final Player target = player();
        final VanishHeads heads;
        Fixture() {
            vanished.add(target.getUniqueId());
            when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);
            heads = spy(new VanishHeads(plugin, player -> vanished.contains(player.getUniqueId()), enabled::get));
            doAnswer(call -> {
                Location position = call.getArgument(1); var display = mock(ItemDisplay.class);
                when(display.getUniqueId()).thenReturn(UUID.randomUUID()); when(display.isValid()).thenReturn(true);
                when(display.getWorld()).thenReturn(position.getWorld());
                when(display.teleport(any(Location.class))).thenReturn(true);
                displays.add(display); owners.put(call.<Player>getArgument(0).getUniqueId(), display); return display;
            }).when(heads).createDisplay(any(), any());
        }
        Player player() {
            var player = mock(Player.class); when(player.getUniqueId()).thenReturn(UUID.randomUUID());
            when(player.isOnline()).thenReturn(true); when(player.getWorld()).thenReturn(world);
            when(player.getEyeLocation()).thenAnswer(ignored -> new Location(world, 1, 65.62, 2));
            return player;
        }
        ItemDisplay targetDisplay() { return owners.get(target.getUniqueId()); }
    }
}
