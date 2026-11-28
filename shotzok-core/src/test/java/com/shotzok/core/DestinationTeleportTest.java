package com.shotzok.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

class DestinationTeleportTest {
    private MockedStatic<Bukkit> bukkit;
    private ShotzokCorePlugin plugin;
    private World world;
    private Player player;
    private DestinationTeleport teleports;
    private final Location destination = new Location(null, 100.5D, 64.0D, -33.5D);

    @BeforeEach
    void setUp() {
        bukkit = mockStatic(Bukkit.class);
        bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
        plugin = mock(ShotzokCorePlugin.class);
        Logger logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        when(plugin.getLogger()).thenReturn(logger);
        when(plugin.isEnabled()).thenReturn(true);
        when(plugin.chunkTickets()).thenReturn(new ChunkTicketRegistry(plugin));
        world = mock(World.class);
        when(world.addPluginChunkTicket(anyInt(), anyInt(), any())).thenReturn(true);
        destination.setWorld(world);
        player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.getName()).thenReturn("Tester");
        teleports = new DestinationTeleport(plugin);
    }

    @AfterEach
    void tearDown() {
        bukkit.close();
    }

    @Test
    void preloadHoldsTheDestinationChunkUntilReleased() {
        CompletableFuture<Chunk> load = new CompletableFuture<>();
        when(world.getChunkAtAsync(anyInt(), anyInt(), anyBoolean())).thenReturn(load);

        DestinationTeleport.Preload preload = teleports.preload(destination);
        verify(world).getChunkAtAsync(6, -3, true);
        verify(world, never()).addPluginChunkTicket(anyInt(), anyInt(), any());

        load.complete(mock(Chunk.class));
        verify(world).addPluginChunkTicket(eq(6), eq(-3), any());

        preload.release();
        preload.release();
        verify(world).removePluginChunkTicket(eq(6), eq(-3), any());
    }

    @Test
    void aWarmupCancelledBeforeTheLoadFinishesNeverTakesATicket() {
        CompletableFuture<Chunk> load = new CompletableFuture<>();
        when(world.getChunkAtAsync(anyInt(), anyInt(), anyBoolean())).thenReturn(load);

        teleports.preload(destination).release();
        load.complete(mock(Chunk.class));

        verify(world, never()).addPluginChunkTicket(anyInt(), anyInt(), any());
    }

    @Test
    void confirmedTeleportReportsSuccessOnceAndReleasesThePreload() {
        CompletableFuture<Chunk> load = CompletableFuture.completedFuture(mock(Chunk.class));
        when(world.getChunkAtAsync(anyInt(), anyInt(), anyBoolean())).thenReturn(load);
        CompletableFuture<Boolean> moved = new CompletableFuture<>();
        when(player.teleportAsync(destination)).thenReturn(moved);
        DestinationTeleport.Preload preload = teleports.preload(destination);
        AtomicReference<Boolean> result = new AtomicReference<>();

        teleports.teleport(player, destination, preload, result::set);

        verify(player, never()).teleport(any(Location.class));
        assertTrue(teleports.inFlight(player.getUniqueId()));
        assertNull(result.get());
        moved.complete(true);
        assertEquals(Boolean.TRUE, result.get());
        assertFalse(teleports.inFlight(player.getUniqueId()));
        verify(world).removePluginChunkTicket(eq(6), eq(-3), any());
    }

    @Test
    void refusedFailedOrThrowingTeleportsAreFailures() {
        AtomicReference<Boolean> result = new AtomicReference<>();

        when(player.teleportAsync(destination)).thenReturn(CompletableFuture.completedFuture(false));
        teleports.teleport(player, destination, null, result::set);
        assertEquals(Boolean.FALSE, result.get());

        result.set(null);
        when(player.teleportAsync(destination))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("boom")));
        teleports.teleport(player, destination, null, result::set);
        assertEquals(Boolean.FALSE, result.get());

        result.set(null);
        when(player.teleportAsync(destination)).thenThrow(new IllegalStateException("boom"));
        teleports.teleport(player, destination, null, result::set);
        assertEquals(Boolean.FALSE, result.get());
        assertFalse(teleports.inFlight(player.getUniqueId()));
    }

    @Test
    void aStaleCompletionDoesNotClearANewerTeleport() {
        CompletableFuture<Boolean> first = new CompletableFuture<>();
        CompletableFuture<Boolean> second = new CompletableFuture<>();
        when(player.teleportAsync(destination)).thenReturn(first, second);

        teleports.teleport(player, destination, null, ignored -> { });
        teleports.forget(player.getUniqueId());
        teleports.teleport(player, destination, null, ignored -> { });
        first.complete(true);

        assertTrue(teleports.inFlight(player.getUniqueId()));
        second.complete(true);
        assertFalse(teleports.inFlight(player.getUniqueId()));
    }
}
