package com.shotzok.advancementxp.data;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PlayerDataChallengeAwardDurabilityTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void keyDeliveryHoldsSurviveRestartWithoutAutomaticReplay() throws Exception {
        JavaPlugin plugin = mock(JavaPlugin.class);
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        UUID playerId = UUID.randomUUID();
        UUID operationId = UUID.randomUUID();
        byte[] chain = bytes(8);
        byte[] receipt = bytes(9);
        PlayerDataService service = new PlayerDataService(
                plugin, temporaryDirectory.toFile());
        PlayerData data = service.get(playerId, "Tester");
        data.setChallengeKeyAwardProof(ChallengeKeyAwardProof.pending(
                3L, chain, operationId, receipt));
        data.setPendingAdvancementKeyReward(
                new PendingAdvancementKeyReward(
                        "minecraft:end/kill_dragon", 30L));
        assertTrue(service.saveDurable(data).get(5, TimeUnit.SECONDS));
        service.shutdown();

        PlayerDataService restarted = new PlayerDataService(
                plugin, temporaryDirectory.toFile());
        PlayerData stored = restarted.get(playerId, "Tester");
        assertEquals(ChallengeKeyAwardProof.State.PENDING,
                stored.challengeKeyAwardProof().state());
        assertEquals(operationId,
                stored.challengeKeyAwardProof().operationId().orElseThrow());
        assertEquals("minecraft:end/kill_dragon",
                stored.pendingAdvancementKeyReward().orElseThrow().advancement());
        assertEquals(30L,
                stored.pendingAdvancementKeyReward().orElseThrow().keys());
        restarted.shutdown();
    }

    @Test
    void progressionResetPreservesExactlyOnceAwardChain()
            throws Exception {
        JavaPlugin plugin = mock(JavaPlugin.class);
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        UUID playerId =
                UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
        byte[] chain = bytes(3);
        byte[] receipt = bytes(4);
        UUID operation =
                UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");

        PlayerDataService service = new PlayerDataService(
                plugin,
                temporaryDirectory.toFile());
        PlayerData data = service.get(playerId, "Tester");
        data.setLevel(9);
        data.setXp(456L);
        data.setRebirths(2);
        data.setChallengeAwardProof(ChallengeAwardProof.applied(
                7L,
                chain,
                operation,
                receipt));
        assertTrue(service.saveDurable(data).get(5, TimeUnit.SECONDS));

        assertTrue(service.reset(playerId).get(5, TimeUnit.SECONDS));
        service.shutdown();

        PlayerDataService restarted = new PlayerDataService(
                plugin,
                temporaryDirectory.toFile());
        PlayerData reset = restarted.get(playerId, "Tester");
        assertEquals(1, reset.level());
        assertEquals(0L, reset.xp());
        assertEquals(0, reset.rebirths());
        assertEquals(7L, reset.challengeAwardProof().sequence());
        assertEquals(
                operation,
                reset.challengeAwardProof().operationId().orElseThrow());
        assertArrayEquals(
                chain,
                reset.challengeAwardProof().chainSha256Bytes());
        restarted.shutdown();
    }

    @Test
    void challengeResetIdReplayNeverClearsNewXpTwiceEvenAfterRestart()
            throws Exception {
        JavaPlugin plugin = mock(JavaPlugin.class);
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        UUID playerId = UUID.randomUUID();
        UUID resetId = UUID.randomUUID();
        PlayerDataService service = new PlayerDataService(
                plugin,
                temporaryDirectory.toFile());
        PlayerData before = service.get(playerId, "Tester");
        before.setLevel(12);
        before.setXp(900L);
        assertTrue(service.saveDurable(before).get(5, TimeUnit.SECONDS));

        assertTrue(service.resetChallengeProgression(
                resetId,
                playerId).get(5, TimeUnit.SECONDS));
        PlayerData after = service.get(playerId, "Tester");
        assertEquals(1, after.level());
        assertEquals(0L, after.xp());
        assertTrue(after.challengeResetProof().matches(
                resetId,
                playerId));

        after.setLevel(4);
        after.setXp(88L);
        assertTrue(service.saveDurable(after).get(5, TimeUnit.SECONDS));
        assertTrue(service.resetChallengeProgression(
                resetId,
                playerId).get(5, TimeUnit.SECONDS));
        assertEquals(4, service.get(playerId, "Tester").level());
        assertEquals(88L, service.get(playerId, "Tester").xp());
        service.shutdown();

        PlayerDataService restarted = new PlayerDataService(
                plugin,
                temporaryDirectory.toFile());
        assertTrue(restarted.resetChallengeProgression(
                resetId,
                playerId).get(5, TimeUnit.SECONDS));
        assertEquals(4, restarted.get(playerId, "Tester").level());
        assertEquals(88L, restarted.get(playerId, "Tester").xp());

        UUID nextResetId = UUID.randomUUID();
        assertTrue(restarted.resetChallengeProgression(
                nextResetId,
                playerId).get(5, TimeUnit.SECONDS));
        assertEquals(1, restarted.get(playerId, "Tester").level());
        assertEquals(0L, restarted.get(playerId, "Tester").xp());
        assertTrue(restarted.get(playerId, "Tester")
                .challengeResetProof()
                .matches(nextResetId, playerId));
        restarted.shutdown();
    }

    @Test
    void challengeResetUnknownSaveOutcomeRetriesProofWithoutSecondClear()
            throws Exception {
        JavaPlugin plugin = mock(JavaPlugin.class);
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        AtomicInteger writes = new AtomicInteger();
        PlayerDataService service = new PlayerDataService(
                plugin,
                temporaryDirectory.toFile(),
                5_000L,
                (file, contents, playerId) -> {
                    if (writes.incrementAndGet() == 1) {
                        return false;
                    }
                    try {
                        Files.writeString(
                                file.toPath(),
                                contents,
                                StandardCharsets.UTF_8);
                        return true;
                    } catch (java.io.IOException exception) {
                        return false;
                    }
                });
        UUID playerId = UUID.randomUUID();
        UUID resetId = UUID.randomUUID();
        PlayerData before = service.get(playerId, "Tester");
        before.setLevel(8);
        before.setXp(700L);

        assertFalse(service.resetChallengeProgression(
                resetId,
                playerId).get(5, TimeUnit.SECONDS));
        PlayerData afterUnknown = service.get(playerId, "Tester");
        afterUnknown.setLevel(2);
        afterUnknown.setXp(15L);
        assertTrue(service.resetChallengeProgression(
                resetId,
                playerId).get(5, TimeUnit.SECONDS));
        assertEquals(2, service.get(playerId, "Tester").level());
        assertEquals(15L, service.get(playerId, "Tester").xp());
        assertEquals(2, writes.get());
        service.shutdown();
    }

    @Test
    void shutdownIsBoundedAndFailsDurableWriteClosedWhenIoStalls()
            throws Exception {
        JavaPlugin plugin = mock(JavaPlugin.class);
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        CountDownLatch writerStarted = new CountDownLatch(1);
        CountDownLatch releaseWriter = new CountDownLatch(1);
        CountDownLatch writerFinished = new CountDownLatch(1);
        AtomicBoolean daemonWorker = new AtomicBoolean();
        PlayerDataService service = new PlayerDataService(
                plugin,
                temporaryDirectory.toFile(),
                100L,
                (file, contents, playerId) -> {
                    daemonWorker.set(Thread.currentThread().isDaemon());
                    writerStarted.countDown();
                    try {
                        boolean released = false;
                        while (!released) {
                            try {
                                releaseWriter.await();
                                released = true;
                            } catch (InterruptedException ignored) {
                                // Simulate a filesystem/provider call that
                                // cannot be cancelled by interruption.
                            }
                        }
                        return true;
                    } finally {
                        writerFinished.countDown();
                    }
                });
        PlayerData data = service.get(
                UUID.fromString(
                        "cccccccc-cccc-cccc-cccc-cccccccccccc"),
                "Blocked");
        CompletableFuture<Boolean> durableWrite =
                service.saveDurable(data);
        assertTrue(writerStarted.await(2, TimeUnit.SECONDS));

        long startedAt = System.nanoTime();
        try {
            service.shutdown();
            long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(
                    System.nanoTime() - startedAt);
            assertTrue(
                    elapsedMillis < 2_000L,
                    "shutdown exceeded its bounded deadline");
            assertFalse(durableWrite.get(1, TimeUnit.SECONDS));
            assertTrue(
                    daemonWorker.get(),
                    "a stalled IO worker must not pin the server JVM");
        } finally {
            releaseWriter.countDown();
            assertTrue(writerFinished.await(2, TimeUnit.SECONDS));
        }
    }

    @Test
    void resetGenerationRejectsAStaleObjectQueuedAfterTheReset()
            throws Exception {
        JavaPlugin plugin = mock(JavaPlugin.class);
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        CountDownLatch oldWriteStarted = new CountDownLatch(1);
        CountDownLatch releaseOldWrite = new CountDownLatch(1);
        AtomicInteger writes = new AtomicInteger();
        PlayerDataService service = new PlayerDataService(
                plugin,
                temporaryDirectory.toFile(),
                5_000L,
                (file, contents, playerId) -> {
                    if (writes.incrementAndGet() == 1) {
                        oldWriteStarted.countDown();
                        try {
                            releaseOldWrite.await();
                        } catch (InterruptedException exception) {
                            Thread.currentThread().interrupt();
                            return false;
                        }
                    }
                    try {
                        Files.writeString(
                                file.toPath(),
                                contents,
                                StandardCharsets.UTF_8);
                        return true;
                    } catch (java.io.IOException exception) {
                        return false;
                    }
                });
        UUID playerId = UUID.randomUUID();
        PlayerData stale = service.get(playerId, "Tester");
        stale.setLevel(12);
        stale.setXp(900L);
        service.save(stale);
        assertTrue(oldWriteStarted.await(2, TimeUnit.SECONDS));

        CompletableFuture<Boolean> reset = service.reset(playerId);
        service.save(stale);
        releaseOldWrite.countDown();

        assertTrue(reset.get(5, TimeUnit.SECONDS));
        service.shutdown();
        assertEquals(2, writes.get());

        PlayerDataService restarted = new PlayerDataService(
                plugin,
                temporaryDirectory.toFile());
        PlayerData stored = restarted.get(playerId, "Tester");
        assertEquals(1, stored.level());
        assertEquals(0L, stored.xp());
        restarted.shutdown();
    }

    private static byte[] bytes(int value) {
        byte[] result = new byte[32];
        java.util.Arrays.fill(result, (byte) value);
        return result;
    }
}
