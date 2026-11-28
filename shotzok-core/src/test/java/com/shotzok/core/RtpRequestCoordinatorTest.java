package com.shotzok.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.io.IOException;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;
import org.mockito.ArgumentCaptor;

class RtpRequestCoordinatorTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void commandAndPortalShareOneSessionAndStaleChunkCallbackCannotTeleport()
            throws Exception {
        try (Fixture fixture = fixture()) {
            CompletableFuture<Chunk> chunk = new CompletableFuture<>();
            when(fixture.world.getChunkAtAsync(anyInt(), anyInt(), anyBoolean()))
                    .thenReturn(chunk);
            RtpRequestFeedback commandFeedback = mock(RtpRequestFeedback.class);
            RtpRequestFeedback portalFeedback = mock(RtpRequestFeedback.class);

            assertEquals(
                    RtpRequestResult.ACCEPTED,
                    fixture.coordinator.request(
                            fixture.player,
                            fixture.spec(RtpRequestOrigin.COMMAND, 0, true, commandFeedback)));
            assertEquals(
                    RtpRequestResult.BUSY,
                    fixture.coordinator.request(
                            fixture.player,
                            fixture.spec(RtpRequestOrigin.PORTAL, 0, false, portalFeedback)));
            verify(portalFeedback).busy(fixture.player);
            assertEquals(1, fixture.coordinator.activeRequestCount());

            fixture.coordinator.cancelAll(RtpCancellationReason.RELOADED);
            chunk.complete(mock(Chunk.class));

            assertEquals(0, fixture.coordinator.activeRequestCount());
            verify(fixture.player, never()).teleport(
                    any(Location.class),
                    any(org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.class));
            verify(commandFeedback, never()).cancelled(
                    fixture.player, RtpCancellationReason.RELOADED);
        }
    }

    @Test
    void meaningfulMovementAndDamageCancelExactlyOneWarmup() throws Exception {
        try (Fixture fixture = fixture()) {
            RtpRequestFeedback movement = mock(RtpRequestFeedback.class);
            assertEquals(
                    RtpRequestResult.ACCEPTED,
                    fixture.coordinator.request(
                            fixture.player,
                            fixture.spec(RtpRequestOrigin.COMMAND, 10, true, movement)));

            fixture.coordinator.handleMove(
                    fixture.player,
                    fixture.start,
                    new Location(fixture.world, 1.0D, 70.0D, 0.0D));

            assertFalse(fixture.coordinator.hasRequest(fixture.playerId));
            verify(movement).cancelled(
                    fixture.player, RtpCancellationReason.MOVED);

            RtpRequestFeedback damaged = mock(RtpRequestFeedback.class);
            fixture.coordinator.request(
                    fixture.player,
                    fixture.spec(RtpRequestOrigin.COMMAND, 10, true, damaged));
            fixture.coordinator.handleDamage(fixture.player);
            fixture.coordinator.handleDamage(fixture.player);

            assertFalse(fixture.coordinator.hasRequest(fixture.playerId));
            verify(damaged).cancelled(
                    fixture.player, RtpCancellationReason.DAMAGED);
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(RtpRequestOrigin.class)
    void warmupMovementAccumulatesFromItsStartRatherThanEachPacket(RtpRequestOrigin origin)
            throws Exception {
        try (Fixture fixture = fixture()) {
            fixture.start.setX(0.75);
            RtpRequestFeedback feedback = mock(RtpRequestFeedback.class);
            fixture.coordinator.request(fixture.player, fixture.spec(origin, 10, true, feedback));
            Location previous = fixture.start;
            for (double distance : new double[] {0.1, 0.5, 0.99}) {
                Location current = fixture.start.clone().add(distance, 0, 0);
                fixture.coordinator.handleMove(fixture.player, previous, current);
                assertTrue(fixture.coordinator.hasRequest(fixture.playerId));
                previous = current;
            }
            verify(feedback, never()).cancelled(any(), any());
            fixture.coordinator.handleMove(fixture.player, previous, fixture.start.clone().add(1, 0, 0));
            assertFalse(fixture.coordinator.hasRequest(fixture.playerId));
            verify(feedback).cancelled(fixture.player, RtpCancellationReason.MOVED);
        }
    }

    @Test
    void durableCooldownIsSharedAndBypassDoesNotCreateParallelRequest()
            throws Exception {
        try (Fixture fixture = fixture()) {
            long now = System.currentTimeMillis();
            fixture.repository.prepare(
                    fixture.playerId,
                    UUID.randomUUID(),
                    now + 60_000L,
                    now).join();
            RtpRequestFeedback command = mock(RtpRequestFeedback.class);
            RtpRequestFeedback portal = mock(RtpRequestFeedback.class);

            assertEquals(
                    RtpRequestResult.COOLDOWN,
                    fixture.coordinator.request(
                            fixture.player,
                            fixture.spec(RtpRequestOrigin.COMMAND, 0, true, command)));
            assertEquals(
                    RtpRequestResult.COOLDOWN,
                    fixture.coordinator.request(
                            fixture.player,
                            fixture.spec(RtpRequestOrigin.PORTAL, 0, false, portal)));
            verify(command).cooldown(any(Player.class), anyLong());
            verify(portal).cooldown(any(Player.class), anyLong());

            when(fixture.player.hasPermission(
                    RtpRequestCoordinator.COOLDOWN_BYPASS_PERMISSION)).thenReturn(true);
            when(fixture.world.getChunkAtAsync(anyInt(), anyInt(), anyBoolean()))
                    .thenReturn(new CompletableFuture<>());
            assertEquals(
                    RtpRequestResult.ACCEPTED,
                    fixture.coordinator.request(
                            fixture.player,
                            fixture.spec(RtpRequestOrigin.COMMAND, 0, true, command)));
            assertEquals(
                    RtpRequestResult.BUSY,
                    fixture.coordinator.request(
                            fixture.player,
                            fixture.spec(RtpRequestOrigin.PORTAL, 0, false, portal)));
        }
    }

    @Test
    void failedTeleportAbortsPreparationAndSuccessfulTeleportStartsCooldown()
            throws Exception {
        try (Fixture fixture = fixture()) {
            configureSafeCandidate(fixture);
            RtpRequestFeedback failed = mock(RtpRequestFeedback.class);
            when(fixture.player.teleport(
                    any(Location.class),
                    any(org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.class)))
                    .thenReturn(false);

            assertEquals(
                    RtpRequestResult.ACCEPTED,
                    fixture.coordinator.request(
                            fixture.player,
                            fixture.spec(RtpRequestOrigin.COMMAND, 0, true, failed)));
            fixture.await(() -> !fixture.coordinator.hasRequest(fixture.playerId));
            await(() -> fixture.repository.remainingMillis(
                    fixture.playerId, System.currentTimeMillis()) == 0L);

            verify(failed).failed(fixture.player);
            assertEquals(
                    0L,
                    fixture.repository.remainingMillis(
                            fixture.playerId, System.currentTimeMillis()));

            RtpRequestFeedback success = mock(RtpRequestFeedback.class);
            when(fixture.player.teleport(
                    any(Location.class),
                    any(org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.class)))
                    .thenReturn(true);
            assertEquals(
                    RtpRequestResult.ACCEPTED,
                    fixture.coordinator.request(
                            fixture.player,
                            fixture.spec(RtpRequestOrigin.PORTAL, 0, false, success)));
            fixture.await(() -> !fixture.coordinator.hasRequest(fixture.playerId));
            await(() -> fixture.repository.remainingMillis(
                    fixture.playerId, System.currentTimeMillis()) > 0L);

            verify(success).success(any(Player.class), any(Location.class));
            assertTrue(fixture.repository.remainingMillis(
                    fixture.playerId, System.currentTimeMillis()) > 0L);
        }
    }

    @Test
    void lifecycleCancellationAndTimeoutInvalidateTheCapturedSession() throws Exception {
        try (Fixture fixture = fixture()) {
            when(fixture.world.getChunkAtAsync(anyInt(), anyInt(), anyBoolean()))
                    .thenReturn(new CompletableFuture<>());
            RtpRequestFeedback feedback = mock(RtpRequestFeedback.class);

            fixture.coordinator.request(
                    fixture.player,
                    fixture.spec(RtpRequestOrigin.COMMAND, 0, true, feedback));
            fixture.coordinator.handleExternalTeleport(
                    fixture.player,
                    new Location(fixture.world, 10.0D, 70.0D, 10.0D),
                    org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.COMMAND);
            assertFalse(fixture.coordinator.hasRequest(fixture.playerId));

            fixture.coordinator.request(
                    fixture.player,
                    fixture.spec(RtpRequestOrigin.COMMAND, 0, true, feedback));
            fixture.coordinator.handleWorldChange(fixture.player);
            assertFalse(fixture.coordinator.hasRequest(fixture.playerId));

            fixture.coordinator.request(
                    fixture.player,
                    fixture.spec(RtpRequestOrigin.COMMAND, 0, true, feedback));
            fixture.coordinator.handleQuit(
                    fixture.player, RtpCancellationReason.QUIT);
            assertFalse(fixture.coordinator.hasRequest(fixture.playerId));

            fixture.coordinator.request(
                    fixture.player,
                    fixture.spec(RtpRequestOrigin.COMMAND, 0, true, feedback));
            ArgumentCaptor<Runnable> timeout = ArgumentCaptor.forClass(Runnable.class);
            verify(fixture.scheduler, atLeastOnce()).runTaskLater(
                    any(org.bukkit.plugin.Plugin.class),
                    timeout.capture(),
                    anyLong());
            timeout.getAllValues().getLast().run();
            assertFalse(fixture.coordinator.hasRequest(fixture.playerId));
            verify(feedback).cancelled(
                    fixture.player, RtpCancellationReason.TIMEOUT);
        }
    }

    @Test
    void missingWorldAndAttemptExhaustionFailWithoutCooldown() throws Exception {
        try (Fixture fixture = fixture()) {
            RtpRequestFeedback feedback = mock(RtpRequestFeedback.class);
            when(fixture.server.getWorld("world")).thenReturn(null);
            assertEquals(
                    RtpRequestResult.MISSING_WORLD,
                    fixture.coordinator.request(
                            fixture.player,
                            fixture.spec(RtpRequestOrigin.COMMAND, 0, true, feedback)));
            assertEquals(
                    0L,
                    fixture.repository.remainingMillis(
                            fixture.playerId, System.currentTimeMillis()));

            when(fixture.server.getWorld("world")).thenReturn(fixture.world);
            CompletableFuture<Chunk> failed = new CompletableFuture<>();
            failed.completeExceptionally(new IOException("injected chunk failure"));
            when(fixture.world.getChunkAtAsync(anyInt(), anyInt(), anyBoolean()))
                    .thenReturn(failed);
            fixture.coordinator.request(
                    fixture.player,
                    fixture.spec(RtpRequestOrigin.COMMAND, 0, true, feedback));

            fixture.drainTicks();
            assertFalse(fixture.coordinator.hasRequest(fixture.playerId));
            verify(feedback, atLeastOnce()).failed(fixture.player);
            assertEquals(
                    0L,
                    fixture.repository.remainingMillis(
                            fixture.playerId, System.currentTimeMillis()));

            when(fixture.world.getChunkAtAsync(anyInt(), anyInt(), anyBoolean()))
                    .thenThrow(new IllegalStateException("injected submission failure"));
            fixture.coordinator.request(
                    fixture.player,
                    fixture.spec(RtpRequestOrigin.PORTAL, 0, false, feedback));

            fixture.drainTicks();
            assertFalse(fixture.coordinator.hasRequest(fixture.playerId));
            assertEquals(
                    0L,
                    fixture.repository.remainingMillis(
                            fixture.playerId, System.currentTimeMillis()));
        }
    }

    @Test
    void destinationLoadsAreBoundedAndLateCancelledLoadsCannotAcquireTickets() throws Exception {
        try (Fixture fixture = fixture()) {
            var pending = new CompletableFuture<Chunk>();
            when(fixture.world.getChunkAtAsync(anyInt(), anyInt(), anyBoolean())).thenReturn(pending);
            for (int i = 0; i < 8; i++) {
                Player player = mock(Player.class);
                when(player.getUniqueId()).thenReturn(UUID.randomUUID());
                when(player.isOnline()).thenReturn(true);
                when(player.getLocation()).thenReturn(fixture.start);
                assertEquals(RtpRequestResult.ACCEPTED, fixture.coordinator.request(player,
                        fixture.spec(RtpRequestOrigin.COMMAND, 0, true, mock(RtpRequestFeedback.class))));
            }
            fixture.tick();
            verify(fixture.world, times(4)).getChunkAtAsync(anyInt(), anyInt(), anyBoolean());
            fixture.coordinator.cancelAll(RtpCancellationReason.RELOADED);
            Chunk chunk = mock(Chunk.class);
            when(chunk.isLoaded()).thenReturn(true);
            pending.complete(chunk);
            fixture.drainTicks();
            verify(fixture.world, never()).addPluginChunkTicket(anyInt(), anyInt(), any());
            assertEquals(0, fixture.coordinator.activeRequestCount());
        }
    }

    @Test
    void generationDisabledProbesWithoutGeneratingAndCountsMissingChunksAsFailures()
            throws Exception {
        try (Fixture fixture = fixture()) {
            // Paper completes a gen=false probe of a never-generated chunk with null.
            when(fixture.world.getChunkAtAsync(anyInt(), anyInt(), anyBoolean()))
                    .thenAnswer(ignored -> CompletableFuture.completedFuture(null));
            RtpRequestFeedback feedback = mock(RtpRequestFeedback.class);
            RtpRequestSpec original = fixture.spec(RtpRequestOrigin.COMMAND, 0, true, feedback);
            fixture.coordinator.request(fixture.player, new RtpRequestSpec(
                    original.origin(), original.target(), original.safety(),
                    original.maximumAttempts(), original.timeoutSeconds(),
                    original.remainsEligible(), feedback, false));

            fixture.drainTicks();

            verify(fixture.world, times(4)).getChunkAtAsync(anyInt(), anyInt(),
                    org.mockito.ArgumentMatchers.eq(false));
            verify(fixture.world, never()).getChunkAtAsync(anyInt(), anyInt(),
                    org.mockito.ArgumentMatchers.eq(true));
            verify(feedback).failed(fixture.player);
            verify(fixture.world, never()).addPluginChunkTicket(anyInt(), anyInt(), any());
            assertFalse(fixture.coordinator.hasRequest(fixture.playerId));
        }
    }

    @Test
    void generationStaysEnabledByDefault() throws Exception {
        try (Fixture fixture = fixture()) {
            RtpRequestSpec spec = fixture.spec(
                    RtpRequestOrigin.COMMAND, 0, true, mock(RtpRequestFeedback.class));
            assertTrue(spec.generateChunks());
            fixture.coordinator.request(fixture.player, spec);
            verify(fixture.world).getChunkAtAsync(anyInt(), anyInt(),
                    org.mockito.ArgumentMatchers.eq(true));
        }
    }

    @Test
    void borderRejectionsYieldWithoutGeneratingChunks() throws Exception {
        try (Fixture fixture = fixture()) {
            when(fixture.world.getWorldBorder().isInside(any())).thenReturn(false);
            RtpRequestFeedback feedback = mock(RtpRequestFeedback.class);
            fixture.coordinator.request(fixture.player, fixture.spec(RtpRequestOrigin.COMMAND, 0, true, feedback));
            assertTrue(fixture.coordinator.hasRequest(fixture.playerId));
            verify(feedback, never()).failed(any());
            fixture.drainTicks();
            verify(feedback).failed(fixture.player);
            verify(fixture.world, never()).getChunkAtAsync(anyInt(), anyInt(), anyBoolean());
        }
    }

    @Test
    void unsafeTallColumnIsScannedOverMultipleTicks() throws Exception {
        try (Fixture fixture = fixture()) {
            configureSafeCandidate(fixture);
            when(fixture.world.getHighestBlockYAt(anyInt(), anyInt(), any(org.bukkit.HeightMap.class))).thenReturn(317);
            Block stone = block(Material.STONE, false, false);
            when(fixture.world.getBlockAt(anyInt(), anyInt(), anyInt()))
                    .thenReturn(stone);
            RtpRequestSpec original = fixture.spec(RtpRequestOrigin.COMMAND, 0, true, mock(RtpRequestFeedback.class));
            RtpTargetProfile target = new RtpTargetProfile("test", "world", 0, 0, 200, 0, 65, 318, 0, 60, true);
            fixture.coordinator.request(fixture.player, new RtpRequestSpec(original.origin(), target,
                    original.safety(), 4, 10, ignored -> true, original.feedback()));
            verify(fixture.world, times(96)).getBlockAt(anyInt(), anyInt(), anyInt());
            fixture.tick();
            verify(fixture.world, times(192)).getBlockAt(anyInt(), anyInt(), anyInt());
            verify(fixture.world, times(1)).getChunkAtAsync(anyInt(), anyInt(), anyBoolean());
            fixture.coordinator.handleDamage(fixture.player);
            fixture.drainTicks();
            verify(fixture.world, times(192)).getBlockAt(anyInt(), anyInt(), anyInt());
            verify(fixture.world).removePluginChunkTicket(anyInt(), anyInt(), any());
        }
    }

    @Test
    void damageDuringSurroundingLoadReleasesDestinationAndIgnoresLateCompletion() throws Exception {
        try (Fixture fixture = fixture()) {
            configureSafeCandidate(fixture);
            Chunk candidate = mock(Chunk.class);
            when(candidate.isLoaded()).thenReturn(true);
            CompletableFuture<Chunk> neighbour = new CompletableFuture<>();
            when(fixture.world.getChunkAtAsync(anyInt(), anyInt(), anyBoolean()))
                    .thenReturn(CompletableFuture.completedFuture(candidate), neighbour);
            fixture.coordinator.request(fixture.player,
                    fixture.spec(RtpRequestOrigin.COMMAND, 0, true, mock(RtpRequestFeedback.class)));
            fixture.coordinator.handleDamage(fixture.player);
            neighbour.complete(candidate);
            fixture.drainTicks();
            verify(fixture.player, never()).teleport(any(Location.class), any(org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.class));
            verify(fixture.world).addPluginChunkTicket(anyInt(), anyInt(), any());
            verify(fixture.world).removePluginChunkTicket(anyInt(), anyInt(), any());
            assertEquals(0, fixture.repository.remainingMillis(fixture.playerId, System.currentTimeMillis()));
        }
    }

    @Test
    void changedDestinationIsRejectedAfterPreloadAndPreparedCooldownIsAborted() throws Exception {
        try (Fixture fixture = fixture()) {
            configureSafeCandidate(fixture);
            RtpRequestFeedback feedback = mock(RtpRequestFeedback.class);
            fixture.coordinator.request(fixture.player, fixture.spec(RtpRequestOrigin.COMMAND, 0, true, feedback));
            // A protection/border change while the asynchronous destination preparation is running.
            when(fixture.world.getWorldBorder().isInside(any())).thenReturn(false);
            fixture.await(() -> !fixture.coordinator.hasRequest(fixture.playerId));
            await(() -> fixture.repository.remainingMillis(fixture.playerId, System.currentTimeMillis()) == 0);
            verify(feedback).failed(fixture.player);
            verify(fixture.player, never()).teleport(any(Location.class), any(org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.class));
            verify(fixture.world, times(9)).removePluginChunkTicket(anyInt(), anyInt(), any());
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(RtpCancellationReason.class)
    void everyCancellationInvalidatesPendingNeighbourWork(RtpCancellationReason reason) throws Exception {
        try (Fixture fixture = fixture()) {
            configureSafeCandidate(fixture);
            Chunk candidate = mock(Chunk.class);
            when(candidate.isLoaded()).thenReturn(true);
            CompletableFuture<Chunk> neighbour = new CompletableFuture<>();
            when(fixture.world.getChunkAtAsync(anyInt(), anyInt(), anyBoolean()))
                    .thenReturn(CompletableFuture.completedFuture(candidate), neighbour);
            fixture.coordinator.request(fixture.player,
                    fixture.spec(RtpRequestOrigin.COMMAND, 0, true, mock(RtpRequestFeedback.class)));
            if (reason == RtpCancellationReason.DISABLED) fixture.coordinator.close();
            else fixture.coordinator.cancelAll(reason);
            neighbour.complete(candidate);
            fixture.drainTicks();
            assertFalse(fixture.coordinator.hasRequest(fixture.playerId));
            verify(fixture.player, never()).teleport(any(Location.class), any(org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.class));
            verify(fixture.world).removePluginChunkTicket(anyInt(), anyInt(), any());
        }
    }

    @Test
    void leavingPortalDuringPreloadCancelsBeforePreparingCooldown() throws Exception {
        try (Fixture fixture = fixture()) {
            configureSafeCandidate(fixture);
            RtpRequestSpec original = fixture.spec(RtpRequestOrigin.PORTAL, 0, false, mock(RtpRequestFeedback.class));
            fixture.coordinator.request(fixture.player, new RtpRequestSpec(original.origin(), original.target(),
                    original.safety(), 4, 10, position -> position.getX() == 0, original.feedback()));
            fixture.coordinator.handleMove(fixture.player, fixture.start, fixture.start.clone().add(1, 0, 0));
            fixture.drainTicks();
            assertFalse(fixture.coordinator.hasRequest(fixture.playerId));
            verify(fixture.player, never()).teleport(any(Location.class), any(org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.class));
            assertEquals(0, fixture.repository.remainingMillis(fixture.playerId, System.currentTimeMillis()));
        }
    }

    @Test
    void cancellationWhilePreparedCommitCallbackIsPendingNeverMovesPlayer() throws Exception {
        try (Fixture fixture = fixture()) {
            configureSafeCandidate(fixture);
            fixture.coordinator.request(fixture.player,
                    fixture.spec(RtpRequestOrigin.COMMAND, 0, true, mock(RtpRequestFeedback.class)));
            // Eight neighbour continuations submit the durable preparation. Do not
            // dispatch its completion until after cancellation of the captured session.
            for (int i = 0; i < 8; i++) fixture.tick();
            await(() -> fixture.repository.remainingMillis(fixture.playerId, System.currentTimeMillis()) > 0);
            fixture.coordinator.handleExternalTeleport(fixture.player, fixture.start.clone().add(20, 0, 0),
                    org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.PLUGIN);
            fixture.drainTicks();
            await(() -> fixture.repository.remainingMillis(fixture.playerId, System.currentTimeMillis()) == 0);
            verify(fixture.player, never()).teleport(any(Location.class), any(org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.class));
            verify(fixture.world, times(9)).removePluginChunkTicket(anyInt(), anyInt(), any());
        }
    }

    @Test
    void uncertainTeleportExceptionRetainsCooldownAndReleasesAllTickets() throws Exception {
        try (Fixture fixture = fixture()) {
            configureSafeCandidate(fixture);
            when(fixture.player.teleport(any(Location.class), any(org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.class)))
                    .thenThrow(new IllegalStateException("injected move failure"));
            RtpRequestFeedback feedback = mock(RtpRequestFeedback.class);
            fixture.coordinator.request(fixture.player, fixture.spec(RtpRequestOrigin.COMMAND, 0, true, feedback));
            fixture.await(() -> !fixture.coordinator.hasRequest(fixture.playerId));
            assertTrue(fixture.repository.remainingMillis(fixture.playerId, System.currentTimeMillis()) > 0);
            verify(feedback).unavailable(fixture.player);
            verify(fixture.world, times(9)).removePluginChunkTicket(anyInt(), anyInt(), any());
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(RtpRequestOrigin.class)
    void destinationPreparesDuringCountdownAndMovesOnlyAfterCountdown(RtpRequestOrigin origin) throws Exception {
        try (Fixture fixture = fixture()) {
            configureSafeCandidate(fixture);
            when(fixture.player.teleport(any(Location.class), any(org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.class)))
                    .thenReturn(true);
            RtpRequestFeedback feedback = mock(RtpRequestFeedback.class);
            fixture.coordinator.request(fixture.player, fixture.spec(origin, 5, true, feedback));
            verify(fixture.world, atLeastOnce()).getChunkAtAsync(anyInt(), anyInt(), anyBoolean());
            fixture.drainTicks();
            verify(fixture.world, times(9)).getChunkAtAsync(anyInt(), anyInt(), anyBoolean());
            verify(fixture.player, never()).teleport(any(Location.class), any(org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.class));
            assertEquals(0, fixture.repository.remainingMillis(fixture.playerId, System.currentTimeMillis()));
            verify(feedback, never()).searching(any());

            ArgumentCaptor<Runnable> countdown = ArgumentCaptor.forClass(Runnable.class);
            verify(fixture.scheduler).runTaskTimer(any(), countdown.capture(), org.mockito.ArgumentMatchers.eq(20L),
                    org.mockito.ArgumentMatchers.eq(20L));
            for (int seconds = 4; seconds >= 1; seconds--) {
                countdown.getValue().run();
                verify(feedback).warmup(fixture.player, seconds);
            }
            fixture.start.setYaw(90);
            fixture.start.setPitch(20);
            fixture.endWarmup(5);
            fixture.await(() -> !fixture.coordinator.hasRequest(fixture.playerId));
            ArgumentCaptor<Location> movedTo = ArgumentCaptor.forClass(Location.class);
            verify(fixture.player).teleport(movedTo.capture(), any(org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.class));
            assertEquals(90, movedTo.getValue().getYaw());
            assertEquals(20, movedTo.getValue().getPitch());
            verify(fixture.world, times(9)).getChunkAtAsync(anyInt(), anyInt(), anyBoolean());
            assertTrue(fixture.repository.remainingMillis(fixture.playerId, System.currentTimeMillis()) > 0);
            verify(feedback).success(any(), any());
        }
    }

    @Test
    void slowLoadAfterCountdownCompletesTheSameRequestWithoutRestartingSearch() throws Exception {
        try (Fixture fixture = fixture()) {
            configureSafeCandidate(fixture);
            Chunk chunk = mock(Chunk.class);
            when(chunk.isLoaded()).thenReturn(true);
            CompletableFuture<Chunk> pending = new CompletableFuture<>();
            when(fixture.world.getChunkAtAsync(anyInt(), anyInt(), anyBoolean()))
                    .thenReturn(pending, CompletableFuture.completedFuture(chunk));
            when(fixture.player.teleport(any(Location.class), any(org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.class)))
                    .thenReturn(true);
            RtpRequestFeedback feedback = mock(RtpRequestFeedback.class);
            fixture.coordinator.request(fixture.player, fixture.spec(RtpRequestOrigin.COMMAND, 5, true, feedback));
            fixture.endWarmup(5);
            verify(feedback).searching(fixture.player);
            verify(fixture.player, never()).teleport(any(Location.class), any(org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.class));
            pending.complete(chunk);
            fixture.await(() -> !fixture.coordinator.hasRequest(fixture.playerId));
            verify(fixture.world, times(9)).getChunkAtAsync(anyInt(), anyInt(), anyBoolean());
            verify(feedback).success(any(), any());
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void movementOrDamageStillCancelsFullyPreparedWarmup(boolean movement) throws Exception {
        try (Fixture fixture = fixture()) {
            configureSafeCandidate(fixture);
            RtpRequestFeedback feedback = mock(RtpRequestFeedback.class);
            fixture.coordinator.request(fixture.player, fixture.spec(RtpRequestOrigin.COMMAND, 5, true, feedback));
            fixture.drainTicks();
            if (movement) fixture.coordinator.handleMove(fixture.player, fixture.start, fixture.start.clone().add(1, 0, 0));
            else fixture.coordinator.handleDamage(fixture.player);
            fixture.endWarmup(5); // Even a stale scheduled warmup callback cannot move the player.
            fixture.drainTicks();
            assertFalse(fixture.coordinator.hasRequest(fixture.playerId));
            verify(feedback).cancelled(fixture.player, movement ? RtpCancellationReason.MOVED : RtpCancellationReason.DAMAGED);
            verify(fixture.world, times(9)).removePluginChunkTicket(anyInt(), anyInt(), any());
            verify(fixture.player, never()).teleport(any(Location.class), any(org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.class));
            assertEquals(0, fixture.repository.remainingMillis(fixture.playerId, System.currentTimeMillis()));
        }
    }

    @Test
    void warmupDoesNotConsumeTheConfiguredSearchTimeout() throws Exception {
        try (Fixture fixture = fixture()) {
            RtpRequestFeedback feedback = mock(RtpRequestFeedback.class);
            fixture.coordinator.request(fixture.player, fixture.spec(RtpRequestOrigin.COMMAND, 20, true, feedback));
            verify(fixture.scheduler).runTaskLater(any(), any(Runnable.class), org.mockito.ArgumentMatchers.eq(600L));
            verify(fixture.scheduler, never()).runTaskLater(any(), any(Runnable.class), org.mockito.ArgumentMatchers.eq(200L));
        }
    }

    @Test
    void instantPermissionSkipsCountdownButStillLoadsDestination() throws Exception {
        try (Fixture fixture = fixture()) {
            configureSafeCandidate(fixture);
            when(fixture.player.hasPermission(RtpRequestCoordinator.INSTANT_PERMISSION)).thenReturn(true);
            when(fixture.player.teleport(any(Location.class), any(org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.class)))
                    .thenReturn(true);
            RtpRequestFeedback feedback = mock(RtpRequestFeedback.class);
            fixture.coordinator.request(fixture.player, fixture.spec(RtpRequestOrigin.COMMAND, 5, true, feedback));
            fixture.await(() -> !fixture.coordinator.hasRequest(fixture.playerId));
            verify(feedback, never()).warmup(any(), anyInt());
            verify(fixture.world, times(9)).getChunkAtAsync(anyInt(), anyInt(), anyBoolean());
            verify(feedback).success(any(), any());
        }
    }

    private Fixture fixture() throws Exception {
        MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
        bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        Server server = mock(Server.class);
        BukkitScheduler scheduler = mock(BukkitScheduler.class);
        BukkitTask task = mock(BukkitTask.class);
        World world = mock(World.class);
        Player player = mock(Player.class);
        UUID playerId = UUID.randomUUID();
        Location start = new Location(world, 0.0D, 70.0D, 0.0D);
        when(plugin.getServer()).thenReturn(server);
        when(plugin.isEnabled()).thenReturn(true);
        when(plugin.getLogger()).thenReturn(java.util.logging.Logger.getAnonymousLogger());
        when(plugin.chunkTickets()).thenReturn(new ChunkTicketRegistry(plugin));
        when(server.getScheduler()).thenReturn(scheduler);
        when(server.getWorld("world")).thenReturn(world);
        java.util.Queue<Runnable> ticks = new java.util.concurrent.ConcurrentLinkedQueue<>();
        when(scheduler.runTaskLater(
                any(org.bukkit.plugin.Plugin.class), any(Runnable.class), anyLong()))
                .thenAnswer(invocation -> {
                    BukkitTask scheduled = mock(BukkitTask.class);
                    java.util.concurrent.atomic.AtomicBoolean cancelled = new java.util.concurrent.atomic.AtomicBoolean();
                    org.mockito.Mockito.doAnswer(ignored -> { cancelled.set(true); return null; })
                            .when(scheduled).cancel();
                    if (invocation.getArgument(2, Long.class) == 1L) {
                        Runnable action = invocation.getArgument(1);
                        ticks.add(() -> { if (!cancelled.get()) action.run(); });
                    }
                    return scheduled;
                });
        when(scheduler.runTaskTimer(
                any(org.bukkit.plugin.Plugin.class),
                any(Runnable.class),
                anyLong(),
                anyLong())).thenReturn(task);
        when(scheduler.runTask(
                any(org.bukkit.plugin.Plugin.class), any(Runnable.class)))
                .thenAnswer(invocation -> {
                    invocation.getArgument(1, Runnable.class).run();
                    return task;
                });
        when(player.getUniqueId()).thenReturn(playerId);
        when(player.getLocation()).thenReturn(start);
        when(player.isOnline()).thenReturn(true);
        when(player.hasPermission(any(String.class))).thenReturn(false);
        WorldBorder border = mock(WorldBorder.class);
        when(world.getWorldBorder()).thenReturn(border);
        when(border.isInside(any(Location.class))).thenReturn(true);
        when(world.addPluginChunkTicket(anyInt(), anyInt(), any())).thenReturn(true);
        when(world.getChunkAtAsync(anyInt(), anyInt(), anyBoolean())).thenReturn(new CompletableFuture<>());
        RtpCooldownRepository repository = new RtpCooldownRepository(
                temporaryDirectory.resolve(UUID.randomUUID() + ".db"), 5_000, 64);
        repository.open(System.currentTimeMillis()).join();
        Thread serverThread = Thread.currentThread();
        RtpRequestCoordinator coordinator =
                new RtpRequestCoordinator(
                        plugin,
                        repository,
                        8,
                        java.time.Clock.systemUTC(),
                        () -> Thread.currentThread() == serverThread,
                        ticks::add);
        return new Fixture(
                bukkit,
                repository,
                coordinator,
                server,
                scheduler,
                world,
                player,
                playerId,
                start,
                ticks);
    }

    private static void configureSafeCandidate(Fixture fixture) {
        Chunk chunk = mock(Chunk.class);
        when(chunk.isLoaded()).thenReturn(true);
        when(fixture.world.getChunkAtAsync(anyInt(), anyInt(), anyBoolean()))
                .thenReturn(CompletableFuture.completedFuture(chunk));
        WorldBorder border = mock(WorldBorder.class);
        when(fixture.world.getWorldBorder()).thenReturn(border);
        when(border.isInside(any(Location.class))).thenReturn(true);
        when(fixture.world.getMinHeight()).thenReturn(-64);
        when(fixture.world.getMaxHeight()).thenReturn(320);
        when(fixture.world.getHighestBlockYAt(anyInt(), anyInt(), any(org.bukkit.HeightMap.class)))
                .thenReturn(64);
        Block ground = block(Material.STONE, false, false);
        Block feet = block(Material.AIR, true, false);
        Block head = block(Material.AIR, true, false);
        when(fixture.world.getBlockAt(anyInt(), org.mockito.ArgumentMatchers.eq(64), anyInt()))
                .thenReturn(ground);
        when(fixture.world.getBlockAt(anyInt(), org.mockito.ArgumentMatchers.eq(65), anyInt()))
                .thenReturn(feet);
        when(fixture.world.getBlockAt(anyInt(), org.mockito.ArgumentMatchers.eq(66), anyInt()))
                .thenReturn(head);
    }

    private static Block block(Material material, boolean passable, boolean liquid) {
        Block block = mock(Block.class);
        when(block.getType()).thenReturn(material);
        when(block.isPassable()).thenReturn(passable);
        when(block.isLiquid()).thenReturn(liquid);
        return block;
    }

    private static void await(java.util.function.BooleanSupplier condition)
            throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            Thread.sleep(10L);
        }
        assertTrue(condition.getAsBoolean());
    }

    private record Fixture(
            MockedStatic<Bukkit> bukkit,
            RtpCooldownRepository repository,
            RtpRequestCoordinator coordinator,
            Server server,
            BukkitScheduler scheduler,
            World world,
            Player player,
            UUID playerId,
            Location start,
            java.util.Queue<Runnable> ticks
    ) implements AutoCloseable {
        void endWarmup(int seconds) {
            ArgumentCaptor<Runnable> warmup = ArgumentCaptor.forClass(Runnable.class);
            verify(scheduler).runTaskLater(any(), warmup.capture(), org.mockito.ArgumentMatchers.eq(seconds * 20L));
            warmup.getValue().run();
        }

        void tick() {
            int count = ticks.size();
            for (int i = 0; i < count; i++) ticks.remove().run();
        }

        void drainTicks() {
            for (int i = 0; i < 200 && !ticks.isEmpty(); i++) tick();
        }

        void await(java.util.function.BooleanSupplier condition) throws InterruptedException {
            RtpRequestCoordinatorTest.await(() -> { tick(); return condition.getAsBoolean(); });
        }

        RtpRequestSpec spec(
                RtpRequestOrigin origin,
                int warmup,
                boolean cancelOnDamage,
                RtpRequestFeedback feedback
        ) {
            RtpTargetProfile target = new RtpTargetProfile(
                    origin.name().toLowerCase(java.util.Locale.ROOT),
                    "world",
                    0,
                    0,
                    200,
                    0,
                    65,
                    65,
                    warmup,
                    60,
                    cancelOnDamage);
            return new RtpRequestSpec(
                    origin,
                    target,
                    new RtpSafetySnapshot(65, true, Set.of(), ignored -> true),
                    4,
                    10,
                    ignored -> true,
                    feedback);
        }

        @Override
        public void close() throws Exception {
            if (Bukkit.isPrimaryThread()) {
                coordinator.close();
            }
            repository.close().join();
            assertTrue(repository.awaitClosed(Duration.ofSeconds(5)));
            bukkit.close();
        }
    }
}
