package com.shotzok.challenges.persistence;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.challenges.phase3.ChallengeClaimAcknowledgement;
import com.shotzok.challenges.phase3.ChallengeClaimRequest;
import com.shotzok.challenges.phase3.ChallengeCycleSnapshot;
import com.shotzok.challenges.phase3.ChallengeMutationResult;
import com.shotzok.challenges.phase3.ChallengePhase3Config;
import com.shotzok.challenges.phase3.ChallengePhase3State;
import com.shotzok.challenges.phase3.ChallengePhase3Status;
import com.shotzok.challenges.phase3.ChallengeReceiptDisposition;
import com.shotzok.challenges.phase3.ChallengeSelectionEvent;
import com.shotzok.challenges.phase3.ChallengeSellDefinition;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.sell.CompletedSellOutboxEvent;
import com.shotzok.economy.sell.CompletedSellReceipt;
import com.shotzok.economy.sell.CompletedSellStreamHead;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class SQLiteChallengePhase3IntegrationTest {
    private static final Instant CYCLE_START =
            Instant.parse("2026-07-30T00:00:00Z");
    private static final Instant COMPLETED_AT = CYCLE_START.plus(Duration.ofHours(1));
    private static final Clock CLOCK = Clock.fixed(
            CYCLE_START.plus(Duration.ofHours(2)),
            ZoneOffset.UTC);
    private static final String DATABASE_ID =
            "0123456789abcdef0123456789abcdef";
    private static final ChallengePhase3Config CONFIG =
            new ChallengePhase3Config(500, 64, 2_000, 3);
    private static final Logger LOGGER =
            Logger.getLogger(SQLiteChallengePhase3IntegrationTest.class.getName());

    @TempDir
    Path temporaryDirectory;

    @Test
    void bootstrapsOnlyItsIsolatedDatabaseAndHydratesSnapshotsAfterRestart()
            throws Exception {
        Path root = Files.createDirectory(
                temporaryDirectory.resolve("Shotzok Core data with spaces"));
        SQLiteChallengePhase3Service service = service(root);
        assertEquals(ChallengePhase3State.READY, await(service.start()).state());
        assertEquals(
                root.resolve("data/challenges/sell-challenges-keys.db")
                        .toAbsolutePath()
                        .normalize(),
                await(service.start()).databasePath());
        assertFalse(Files.exists(root.resolve("data/economy/money.db")));
        assertEquals(
                ChallengePhase3Status.APPLIED,
                await(service.installCycle(cycle())).status());
        assertEquals(
                ChallengePhase3Status.APPLIED,
                await(service.appendSelection(selection())).status());
        await(service.bindSource(new CompletedSellStreamHead(DATABASE_ID, 0L), 0L));
        await(service.shutdown());

        try (var connection = DriverManager.getConnection(
                "jdbc:sqlite:" + root.resolve("data/challenges/sell-challenges-keys.db"));
             var application = connection.prepareStatement("PRAGMA application_id");
             var applicationResult = application.executeQuery();
             var version = connection.prepareStatement("PRAGMA user_version");
             var versionResult = version.executeQuery();
             var journal = connection.prepareStatement("PRAGMA journal_mode");
             var journalResult = journal.executeQuery()) {
            assertTrue(applicationResult.next());
            assertEquals(ChallengeSchema.APPLICATION_ID, applicationResult.getInt(1));
            assertTrue(versionResult.next());
            assertEquals(ChallengeSchema.LATEST_VERSION, versionResult.getInt(1));
            assertTrue(journalResult.next());
            assertEquals("wal", journalResult.getString(1).toLowerCase());
        }

        SQLiteChallengePhase3Service restarted = service(root);
        assertEquals(ChallengePhase3State.READY, await(restarted.start()).state());
        ChallengeCycleSnapshot hydratedCycle =
                await(restarted.cycleAt(COMPLETED_AT)).orElseThrow();
        assertEquals(
                hydratedCycle.cycleId(),
                await(restarted.cycle("daily-2026-07-30"))
                        .orElseThrow()
                        .cycleId());
        assertEquals(cycle().cycleId(), hydratedCycle.cycleId());
        assertArrayEquals(cycle().policySha256(), hydratedCycle.policySha256());
        assertEquals(
                cycle().definitions().getFirst().materialKeys(),
                hydratedCycle.definitions().getFirst().materialKeys());
        ChallengeSelectionEvent hydrated =
                await(restarted.effectiveSelection("daily-2026-07-30", COMPLETED_AT))
                        .orElseThrow();
        assertEquals(selection().eventId(), hydrated.eventId());
        assertArrayEquals(
                selection().selectionSha256(),
                hydrated.selectionSha256());
        assertEquals(
                DATABASE_ID,
                await(restarted.streamState()).orElseThrow().sourceDatabaseId());
        await(restarted.shutdown());
    }

    @Test
    void concurrentReplayUsesEnvelopeCursorAndPreservesMultiRunOverflow()
            throws Exception {
        Path root = Files.createDirectory(temporaryDirectory.resolve("replay"));
        SQLiteChallengePhase3Service service = service(root);
        await(service.start());
        install(service, 6L, 7L);
        CompletedSellOutboxEvent event = validEvent(7L, 99L, 250L, 50L);

        List<CompletableFuture<com.shotzok.challenges.phase3.ChallengeReceiptDecision>>
                futures = java.util.stream.IntStream.range(0, 12)
                .mapToObj(ignored -> service.consume(
                        new CompletedSellStreamHead(DATABASE_ID, 7L),
                        event))
                .toList();
        CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new))
                .get(15, TimeUnit.SECONDS);
        assertEquals(
                1L,
                futures.stream().map(CompletableFuture::join)
                        .filter(decision -> !decision.replay())
                        .count());
        assertTrue(futures.stream().map(CompletableFuture::join)
                .allMatch(decision ->
                        decision.disposition() == ChallengeReceiptDisposition.APPLIED));

        var progress = await(service.progress(
                event.receipt().playerId(),
                "daily-2026-07-30")).getFirst();
        assertEquals(250L, progress.earnedCents());
        assertEquals(100L, progress.progressCents());
        assertEquals(2L, progress.claimableRuns());
        assertEquals(
                1,
                await(service.claimableProgress(event.receipt().playerId(), 10)).size());
        assertEquals(7L, scalarLong(root, """
                SELECT cursor_sequence FROM challenge_sell_stream_state
                """));
        assertNotEquals(
                event.receipt().sequence(),
                scalarLong(root, """
                        SELECT cursor_sequence FROM challenge_sell_stream_state
                        """));
        assertEquals(1L, scalarLong(root, """
                SELECT COUNT(*) FROM challenge_sell_decisions
                """));
        assertEquals(250L, scalarLong(root, """
                SELECT credited_cents FROM challenge_sell_decision_credits
                """));

        CompletedSellOutboxEvent invalid = withReceiptHash(
                validEvent(8L, 100L, 10L, 10L),
                hash(99));
        var quarantined = await(service.consume(
                new CompletedSellStreamHead(DATABASE_ID, 8L),
                invalid));
        assertEquals(
                ChallengeReceiptDisposition.QUARANTINED,
                quarantined.disposition());
        assertEquals("RECEIPT_SHA256_MISMATCH", quarantined.reasonCode());
        assertEquals(8L, scalarLong(root, """
                SELECT cursor_sequence FROM challenge_sell_stream_state
                """));
        assertEquals(
                250L,
                await(service.progress(
                        event.receipt().playerId(),
                        "daily-2026-07-30")).getFirst().earnedCents());
        await(service.shutdown());
    }

    @Test
    void receiptFromEntirelyMissedCycleIsPermanentNoOpAndDoesNotWedgeLaterCycle()
            throws Exception {
        Path root = Files.createDirectory(
                temporaryDirectory.resolve("missed-cycle-no-op"));
        SQLiteChallengePhase3Service service = service(root);
        await(service.start());
        await(service.bindSource(
                new CompletedSellStreamHead(DATABASE_ID, 2L),
                0L));
        UUID playerId = UUID.randomUUID();
        CompletedSellOutboxEvent missed = validEventAt(
                1L,
                1L,
                playerId,
                CYCLE_START.minus(Duration.ofDays(1)),
                75L,
                0L);

        var noOp = await(service.consume(
                new CompletedSellStreamHead(DATABASE_ID, 2L),
                missed));

        assertEquals(ChallengeReceiptDisposition.NO_OP, noOp.disposition());
        assertEquals("NO_PERSISTED_CYCLE", noOp.reasonCode());
        await(service.installCycle(cycle()));
        await(service.appendSelection(selection()));
        CompletedSellOutboxEvent current = validEventAt(
                2L,
                2L,
                playerId,
                COMPLETED_AT,
                50L,
                0L);
        assertEquals(
                ChallengeReceiptDisposition.APPLIED,
                await(service.consume(
                        new CompletedSellStreamHead(DATABASE_ID, 2L),
                        current)).disposition());
        assertEquals(
                50L,
                await(service.progress(playerId, cycle().cycleId()))
                        .getFirst()
                        .earnedCents());
        assertEquals(2L, scalarLong(root, """
                SELECT cursor_sequence FROM challenge_sell_stream_state
                """));
        await(service.shutdown());
    }

    @Test
    void claimSagaSurvivesRestartChainsAwardsAndAcknowledgesRunsOnce()
            throws Exception {
        Path root = Files.createDirectory(temporaryDirectory.resolve("claims"));
        SQLiteChallengePhase3Service service = service(root);
        await(service.start());
        install(service, 6L, 7L);
        CompletedSellOutboxEvent event = validEvent(7L, 21L, 250L, 50L);
        await(service.consume(new CompletedSellStreamHead(DATABASE_ID, 7L), event));

        ChallengeClaimRequest firstRequest = new ChallengeClaimRequest(
                UUID.randomUUID(),
                event.receipt().playerId(),
                "daily-2026-07-30",
                "sell-stone",
                15L,
                hash(41));
        SQLiteChallengePhase3Service claimService = service;
        var concurrentClaims = java.util.stream.IntStream.range(0, 12)
                .mapToObj(ignored -> claimService.prepareClaim(firstRequest))
                .toList();
        CompletableFuture.allOf(
                        concurrentClaims.toArray(CompletableFuture[]::new))
                .get(15, TimeUnit.SECONDS);
        assertEquals(
                1L,
                concurrentClaims.stream()
                        .map(CompletableFuture::join)
                        .filter(result -> result.status()
                                == ChallengePhase3Status.PREPARED)
                        .count());
        assertTrue(concurrentClaims.stream()
                .map(CompletableFuture::join)
                .allMatch(result -> result.status()
                        == ChallengePhase3Status.PREPARED
                        || result.status()
                        == ChallengePhase3Status.ALREADY_PREPARED));
        var first = concurrentClaims.getFirst().join();
        assertEquals(1L, first.claim().orElseThrow().awardSequence());
        assertEquals(1, await(service.pendingClaims(10)).size());
        assertEquals(
                first.claim().orElseThrow().claimId(),
                await(service.pendingClaims(
                        event.receipt().playerId(),
                        1)).getFirst().claimId());
        assertTrue(await(service.pendingClaims(UUID.randomUUID(), 1)).isEmpty());
        assertEquals(
                ChallengePhase3Status.IN_FLIGHT,
                await(resetPlayer(
                        service,
                        event.receipt().playerId())).status());
        await(service.shutdown());

        service = service(root);
        await(service.start());
        var recovered = await(service.pendingClaims(10)).getFirst();
        assertEquals(firstRequest.claimId(), recovered.claimId());
        ChallengeClaimAcknowledgement firstAck = new ChallengeClaimAcknowledgement(
                recovered.claimId(),
                UUID.randomUUID(),
                recovered.awardSequence(),
                recovered.awardChainSha256(),
                hash(51));
        assertEquals(
                ChallengePhase3Status.ACKED,
                await(service.acknowledgeClaim(firstAck)).status());
        assertEquals(
                recovered.claimId(),
                await(service.latestAcknowledgedClaim(
                        event.receipt().playerId()))
                        .orElseThrow()
                        .claimId());
        assertEquals(
                ChallengePhase3Status.ALREADY_ACKED,
                await(service.acknowledgeClaim(firstAck)).status());
        var afterFirst = await(service.progress(
                event.receipt().playerId(),
                "daily-2026-07-30")).getFirst();
        assertEquals(250L, afterFirst.earnedCents());
        assertEquals(1L, afterFirst.claimedRuns());
        assertEquals(1L, afterFirst.claimableRuns());

        ChallengeClaimRequest secondRequest = new ChallengeClaimRequest(
                UUID.randomUUID(),
                event.receipt().playerId(),
                "daily-2026-07-30",
                "sell-stone",
                20L,
                hash(42));
        var second = await(service.prepareClaim(secondRequest));
        assertEquals(2L, second.claim().orElseThrow().awardSequence());
        assertArrayEquals(
                recovered.awardChainSha256(),
                second.claim().orElseThrow().previousAwardChainSha256());
        ChallengeClaimAcknowledgement secondAck = new ChallengeClaimAcknowledgement(
                secondRequest.claimId(),
                UUID.randomUUID(),
                2L,
                second.claim().orElseThrow().awardChainSha256(),
                hash(52));
        await(service.acknowledgeClaim(secondAck));
        assertEquals(
                2L,
                await(service.latestAcknowledgedClaim(
                        event.receipt().playerId()))
                        .orElseThrow()
                        .awardSequence());
        var afterSecond = await(service.progress(
                event.receipt().playerId(),
                "daily-2026-07-30")).getFirst();
        assertEquals(250L, afterSecond.earnedCents());
        assertEquals(2L, afterSecond.claimedRuns());
        assertEquals(50L, afterSecond.progressCents());

        assertEquals(
                ChallengePhase3Status.APPLIED,
                await(resetPlayer(
                        service,
                        event.receipt().playerId())).status());
        var reset = await(service.progress(
                event.receipt().playerId(),
                "daily-2026-07-30")).getFirst();
        assertEquals(200L, reset.earnedCents());
        assertEquals(0L, reset.progressCents());
        assertEquals(2L, reset.claimedRuns());
        assertTrue(await(service.claimableProgress(
                event.receipt().playerId(),
                10)).isEmpty());
        assertEquals(2L, scalarLong(root, """
                SELECT COUNT(*) FROM challenge_xp_claims WHERE state = 'ACKED'
                """));
        assertTrue(await(service.integrityReport()).healthy());
        await(service.shutdown());
    }

    @Test
    void selectionBoundaryIsDeterministicAndEarlierNoOpNeverBecomesRetroactive()
            throws Exception {
        Path root = Files.createDirectory(
                temporaryDirectory.resolve("selection-boundary"));
        SQLiteChallengePhase3Service service = service(root);
        await(service.start());
        ChallengeCycleSnapshot cycle = new ChallengeCycleSnapshot(
                "daily-2026-07-30",
                4L,
                CYCLE_START,
                CYCLE_START.plus(Duration.ofDays(1)),
                hash(61),
                List.of(
                        new ChallengeSellDefinition(
                                "sell-dirt",
                                100L,
                                10L,
                                List.of("minecraft:dirt"),
                                hash(62)),
                        new ChallengeSellDefinition(
                                "sell-stone",
                                100L,
                                10L,
                                List.of("minecraft:stone"),
                                hash(63))));
        await(service.installCycle(cycle));
        await(service.appendSelection(new ChallengeSelectionEvent(
                UUID.randomUUID(),
                cycle.cycleId(),
                CYCLE_START,
                List.of("sell-stone"),
                hash(64))));
        await(service.bindSource(
                new CompletedSellStreamHead(DATABASE_ID, 3L),
                0L));

        UUID playerId = UUID.randomUUID();
        CompletedSellOutboxEvent beforeChange = validEventAt(
                1L,
                1L,
                playerId,
                CYCLE_START.plus(Duration.ofHours(1)),
                0L,
                25L);
        var noOp = await(service.consume(
                new CompletedSellStreamHead(DATABASE_ID, 3L),
                beforeChange));
        assertEquals(ChallengeReceiptDisposition.NO_OP, noOp.disposition());
        assertEquals("NO_MATCHING_SELL_LINES", noOp.reasonCode());

        Instant change = CYCLE_START.plus(Duration.ofHours(2));
        await(service.appendSelection(new ChallengeSelectionEvent(
                UUID.randomUUID(),
                cycle.cycleId(),
                change,
                List.of("sell-dirt"),
                hash(65))));
        assertTrue(await(service.consume(
                new CompletedSellStreamHead(DATABASE_ID, 3L),
                beforeChange)).replay());

        CompletedSellOutboxEvent justBefore = validEventAt(
                2L,
                2L,
                playerId,
                change.minusMillis(1L),
                20L,
                0L);
        CompletedSellOutboxEvent atBoundary = validEventAt(
                3L,
                3L,
                playerId,
                change,
                0L,
                30L);
        assertEquals(
                ChallengeReceiptDisposition.APPLIED,
                await(service.consume(
                        new CompletedSellStreamHead(DATABASE_ID, 3L),
                        justBefore)).disposition());
        assertEquals(
                ChallengeReceiptDisposition.APPLIED,
                await(service.consume(
                        new CompletedSellStreamHead(DATABASE_ID, 3L),
                        atBoundary)).disposition());

        var progress = await(service.progress(playerId, cycle.cycleId()));
        assertEquals(2, progress.size());
        assertEquals(
                30L,
                progress.stream()
                        .filter(value -> value.definitionId().equals("sell-dirt"))
                        .findFirst()
                        .orElseThrow()
                        .earnedCents());
        assertEquals(
                20L,
                progress.stream()
                        .filter(value -> value.definitionId().equals("sell-stone"))
                        .findFirst()
                        .orElseThrow()
                        .earnedCents());
        assertEquals(3L, scalarLong(root, """
                SELECT cursor_sequence FROM challenge_sell_stream_state
                """));
        await(service.shutdown());
    }

    @Test
    void transactionFaultRollsBackProgressDecisionAndCursorBeforeSafeReplay()
            throws Exception {
        Path root = Files.createDirectory(temporaryDirectory.resolve("fault"));
        AtomicBoolean injected = new AtomicBoolean();
        ChallengeStoreFaultInjector fault = point -> {
            if (point == ChallengeStoreFaultInjector.FaultPoint.AFTER_PROGRESS_UPDATE
                    && injected.compareAndSet(false, true)) {
                throw new java.sql.SQLException("Injected receipt transaction fault.");
            }
        };
        SQLiteChallengePhase3Service faultedService = service(root, fault);
        await(faultedService.start());
        install(faultedService, 6L, 7L);
        CompletedSellOutboxEvent event = validEvent(7L, 77L, 250L, 50L);
        assertThrows(
                Exception.class,
                () -> await(faultedService.consume(
                        new CompletedSellStreamHead(DATABASE_ID, 7L),
                        event)));
        assertEquals(ChallengePhase3State.FAILED, faultedService.state());
        await(faultedService.shutdown());
        assertEquals(0L, scalarLong(root, """
                SELECT COUNT(*) FROM challenge_sell_decisions
                """));
        assertEquals(0L, scalarLong(root, """
                SELECT COUNT(*) FROM challenge_progress
                """));
        assertEquals(6L, scalarLong(root, """
                SELECT cursor_sequence FROM challenge_sell_stream_state
                """));

        SQLiteChallengePhase3Service service = service(root);
        await(service.start());
        assertEquals(
                ChallengeReceiptDisposition.APPLIED,
                await(service.consume(
                        new CompletedSellStreamHead(DATABASE_ID, 7L),
                        event)).disposition());
        var failedBinding = await(service.bindSource(
                new CompletedSellStreamHead(
                        "fedcba9876543210fedcba9876543210",
                        7L),
                6L));
        assertEquals(ChallengePhase3State.FAILED, failedBinding.state());
        assertEquals(1L, scalarLong(root, """
                SELECT COUNT(*) FROM challenge_sell_decisions
                """));
        await(service.shutdown());
    }

    @Test
    void unknownCommitOutcomeConvergesWithoutDuplicateProgressOrXpClaim()
            throws Exception {
        Path root = Files.createDirectory(
                temporaryDirectory.resolve("unknown-commit"));
        AtomicBoolean injectAfterCommit = new AtomicBoolean();
        ChallengeStoreFaultInjector fault = point -> {
            if (point == ChallengeStoreFaultInjector.FaultPoint.AFTER_COMMIT
                    && injectAfterCommit.compareAndSet(true, false)) {
                throw new java.sql.SQLException(
                        "Injected acknowledgement loss after commit.");
            }
        };
        SQLiteChallengePhase3Service faulted = service(root, fault);
        await(faulted.start());
        install(faulted, 0L, 1L);
        CompletedSellOutboxEvent event = validEvent(1L, 1L, 250L, 50L);
        injectAfterCommit.set(true);
        assertThrows(
                Exception.class,
                () -> await(faulted.consume(
                        new CompletedSellStreamHead(DATABASE_ID, 1L),
                        event)));
        assertEquals(ChallengePhase3State.FAILED, faulted.state());
        await(faulted.shutdown());

        SQLiteChallengePhase3Service service = service(root);
        await(service.start());
        assertEquals(
                250L,
                await(service.progress(
                        event.receipt().playerId(),
                        cycle().cycleId())).getFirst().earnedCents());
        assertTrue(await(service.consume(
                new CompletedSellStreamHead(DATABASE_ID, 1L),
                event)).replay());
        ChallengeClaimRequest claimRequest = new ChallengeClaimRequest(
                UUID.randomUUID(),
                event.receipt().playerId(),
                cycle().cycleId(),
                "sell-stone",
                15L,
                hash(81));
        var prepared = await(service.prepareClaim(claimRequest))
                .claim()
                .orElseThrow();
        await(service.shutdown());

        AtomicBoolean injectAck = new AtomicBoolean(true);
        ChallengeStoreFaultInjector ackFault = point -> {
            if (point == ChallengeStoreFaultInjector.FaultPoint.AFTER_COMMIT
                    && injectAck.compareAndSet(true, false)) {
                throw new java.sql.SQLException(
                        "Injected claim acknowledgement loss after commit.");
            }
        };
        SQLiteChallengePhase3Service unknownAck =
                service(root, CONFIG, ackFault);
        await(unknownAck.start());
        ChallengeClaimAcknowledgement acknowledgement =
                new ChallengeClaimAcknowledgement(
                        prepared.claimId(),
                        UUID.randomUUID(),
                        prepared.awardSequence(),
                        prepared.awardChainSha256(),
                        hash(82));
        assertThrows(
                Exception.class,
                () -> await(unknownAck.acknowledgeClaim(acknowledgement)));
        assertEquals(ChallengePhase3State.FAILED, unknownAck.state());
        await(unknownAck.shutdown());

        SQLiteChallengePhase3Service recovered = service(root);
        await(recovered.start());
        assertTrue(await(recovered.pendingClaims(10)).isEmpty());
        assertEquals(
                1L,
                await(recovered.progress(
                        event.receipt().playerId(),
                        cycle().cycleId())).getFirst().claimedRuns());
        assertEquals(
                ChallengePhase3Status.ALREADY_ACKED,
                await(recovered.acknowledgeClaim(acknowledgement)).status());
        assertEquals(
                1L,
                scalarLong(root, """
                        SELECT COUNT(*) FROM challenge_xp_claims
                        WHERE state = 'ACKED'
                        """));
        await(recovered.shutdown());
    }

    @Test
    void forcedShutdownTerminatesEveryAcceptedFutureAndClosesTheStore()
            throws Exception {
        Path root = Files.createDirectory(
                temporaryDirectory.resolve("forced-shutdown"));
        CountDownLatch enteredReceiptDecision = new CountDownLatch(1);
        CountDownLatch blockUntilInterrupted = new CountDownLatch(1);
        ChallengeStoreFaultInjector blocker = point -> {
            if (point
                    == ChallengeStoreFaultInjector.FaultPoint
                    .BEFORE_RECEIPT_DECISION) {
                enteredReceiptDecision.countDown();
                try {
                    blockUntilInterrupted.await();
                } catch (InterruptedException exception) {
                    throw new java.sql.SQLException(
                            "Injected interruptible receipt stall.",
                            exception);
                }
            }
        };
        ChallengePhase3Config shutdownConfig =
                new ChallengePhase3Config(100, 64, 1_100, 3);
        SQLiteChallengePhase3Service service =
                service(root, shutdownConfig, blocker);
        await(service.start());
        install(service, 6L, 7L);

        CompletableFuture<?> running = service.consume(
                new CompletedSellStreamHead(DATABASE_ID, 7L),
                validEvent(7L, 78L, 50L, 25L));
        assertTrue(enteredReceiptDecision.await(5, TimeUnit.SECONDS));
        var queued = java.util.stream.IntStream.range(0, 16)
                .mapToObj(ignored -> service.integrityReport())
                .toList();

        var report = await(service.shutdown());

        assertTrue(report.forced());
        assertEquals(report.acceptedOperations(), report.completedOperations());
        assertEquals(ChallengePhase3State.CLOSED, report.state());
        assertThrows(Exception.class, () -> await(running));
        for (CompletableFuture<?> future : queued) {
            assertThrows(Exception.class, () -> await(future));
        }

        SQLiteChallengePhase3Service restarted = service(root);
        assertEquals(ChallengePhase3State.READY, await(restarted.start()).state());
        await(restarted.shutdown());
    }

    @Test
    void pluginDisableBarrierWaitsForAcceptedWorkAndStoreClose()
            throws Exception {
        Path root = Files.createDirectory(
                temporaryDirectory.resolve("plugin-disable-barrier"));
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch deliveryEntered = new CountDownLatch(1);
        CountDownLatch releaseDelivery = new CountDownLatch(1);
        CountDownLatch closed = new CountDownLatch(1);
        AtomicBoolean armed = new AtomicBoolean();
        ChallengeStoreFaultInjector blocker = point -> {
            if (armed.get()
                    && point
                    == ChallengeStoreFaultInjector.FaultPoint
                    .BEFORE_RECEIPT_DECISION) {
                entered.countDown();
                try {
                    release.await();
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new java.sql.SQLException(
                            "Injected graceful shutdown interruption.",
                            exception);
                }
            } else if (point
                    == ChallengeStoreFaultInjector.FaultPoint
                    .AFTER_CONNECTION_CLOSE) {
                closed.countDown();
            }
        };
        SQLiteChallengePhase3Service service =
                service(root, CONFIG, blocker);
        await(service.start());
        install(service, 6L, 7L);
        armed.set(true);
        CompletableFuture<?> accepted = service.consume(
                new CompletedSellStreamHead(DATABASE_ID, 7L),
                validEvent(7L, 177L, 50L, 25L));
        accepted.whenComplete((value, failure) -> {
            deliveryEntered.countDown();
            try {
                releaseDelivery.await();
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        });
        assertTrue(entered.await(5, TimeUnit.SECONDS));

        CompletableFuture<com.shotzok.challenges.phase3.ChallengeShutdownReport>
                disable = CompletableFuture.supplyAsync(
                service::shutdownAndAwait);
        Thread.sleep(100L);
        assertFalse(
                disable.isDone(),
                "the plugin disable barrier returned before accepted work");
        release.countDown();
        assertTrue(deliveryEntered.await(5, TimeUnit.SECONDS));
        Thread.sleep(100L);
        assertFalse(
                disable.isDone(),
                "the plugin disable barrier returned before result delivery");
        releaseDelivery.countDown();

        var report = disable.get(10, TimeUnit.SECONDS);
        assertFalse(report.forced());
        assertEquals(
                report.acceptedOperations(),
                report.completedOperations());
        assertTrue(closed.await(1, TimeUnit.SECONDS));
        assertTrue(accepted.isDone());

        SQLiteChallengePhase3Service restarted = service(root);
        assertEquals(
                ChallengePhase3State.READY,
                await(restarted.start()).state());
        await(restarted.shutdown());
    }

    @Test
    void nonInterruptibleOperationCannotExceedTheBoundedShutdownFuture()
            throws Exception {
        Path root = Files.createDirectory(
                temporaryDirectory.resolve("bounded-forced-shutdown"));
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch closed = new CountDownLatch(1);
        ChallengeStoreFaultInjector blocker = point -> {
            if (point
                    == ChallengeStoreFaultInjector.FaultPoint
                    .BEFORE_RECEIPT_DECISION) {
                entered.countDown();
                while (release.getCount() != 0L) {
                    try {
                        release.await(25L, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException ignored) {
                        // Deliberately model a native/JDBC call that ignores interruption.
                    }
                }
            } else if (point
                    == ChallengeStoreFaultInjector.FaultPoint
                    .AFTER_CONNECTION_CLOSE) {
                closed.countDown();
            }
        };
        ChallengePhase3Config shutdownConfig =
                new ChallengePhase3Config(100, 64, 1_100, 3);
        SQLiteChallengePhase3Service service =
                service(root, shutdownConfig, blocker);
        await(service.start());
        install(service, 6L, 7L);
        CompletableFuture<?> running = service.consume(
                new CompletedSellStreamHead(DATABASE_ID, 7L),
                validEvent(7L, 79L, 50L, 25L));
        assertTrue(entered.await(5, TimeUnit.SECONDS));

        long started = System.nanoTime();
        var report = service.shutdown().get(4, TimeUnit.SECONDS);
        long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(
                System.nanoTime() - started);

        assertTrue(report.forced());
        assertTrue(
                elapsedMillis < 3_500L,
                "bounded shutdown took " + elapsedMillis + "ms");
        assertThrows(Exception.class, () -> await(running));

        release.countDown();
        assertTrue(closed.await(5, TimeUnit.SECONDS));
        SQLiteChallengePhase3Service restarted = service(root);
        assertEquals(ChallengePhase3State.READY, await(restarted.start()).state());
        await(restarted.shutdown());
    }

    @Test
    void checkpointFailureStillClosesConnectionBeforeReleasingTheProcessLock()
            throws Exception {
        Path root = Files.createDirectory(
                temporaryDirectory.resolve("checkpoint-close"));
        AtomicBoolean injected = new AtomicBoolean();
        AtomicBoolean connectionClosed = new AtomicBoolean();
        ChallengeStoreFaultInjector fault = point -> {
            if (point
                    == ChallengeStoreFaultInjector.FaultPoint
                    .BEFORE_WAL_CHECKPOINT
                    && injected.compareAndSet(false, true)) {
                throw new java.sql.SQLException(
                        "Injected WAL checkpoint failure.");
            }
            if (point
                    == ChallengeStoreFaultInjector.FaultPoint
                    .AFTER_CONNECTION_CLOSE) {
                connectionClosed.set(true);
            }
        };
        SQLiteChallengePhase3Service service = service(root, fault);
        assertEquals(ChallengePhase3State.READY, await(service.start()).state());

        assertEquals(
                ChallengePhase3State.CLOSED,
                await(service.shutdown()).state());
        assertTrue(injected.get());
        assertTrue(connectionClosed.get());

        SQLiteChallengePhase3Service restarted = service(root);
        assertEquals(ChallengePhase3State.READY, await(restarted.start()).state());
        await(restarted.shutdown());
    }

    @Test
    void semanticStartupFailureCleansConnectionAndProcessLockBeforeReporting()
            throws Exception {
        Path root = Files.createDirectory(
                temporaryDirectory.resolve("startup-cleanup"));
        ChallengeStoreFaultInjector fault = point -> {
            if (point
                    == ChallengeStoreFaultInjector.FaultPoint
                    .BEFORE_SEMANTIC_INTEGRITY_CHECK) {
                throw new java.sql.SQLException(
                        "Injected semantic integrity failure.");
            }
        };
        SQLiteChallengePhase3Service failed = service(root, fault);

        var startup = await(failed.start());

        assertEquals(ChallengePhase3State.FAILED, startup.state());
        assertEquals("INTEGRITY_CHECK_FAILED", startup.failureCode());
        SQLiteChallengePhase3Service replacement = service(root);
        assertEquals(
                ChallengePhase3State.READY,
                await(replacement.start()).state());
        await(replacement.shutdown());
        await(failed.shutdown());
    }

    @Test
    void auditedResetReconcilesAndForgedProgressFailsClosedOnRestart()
            throws Exception {
        Path root = Files.createDirectory(
                temporaryDirectory.resolve("reset-reconciliation"));
        SQLiteChallengePhase3Service service = service(root);
        await(service.start());
        install(service, 0L, 1L);
        CompletedSellOutboxEvent event = validEvent(1L, 1L, 250L, 50L);
        await(service.consume(
                new CompletedSellStreamHead(DATABASE_ID, 1L),
                event));
        assertEquals(
                ChallengePhase3Status.APPLIED,
                await(resetPlayer(
                        service,
                        event.receipt().playerId())).status());
        assertTrue(await(service.integrityReport()).healthy());
        assertEquals(250L, scalarLong(root, """
                SELECT discarded_cents FROM challenge_player_resets
                """));
        assertEquals(250L, scalarLong(root, """
                SELECT discarded_cents FROM challenge_player_reset_rows
                """));
        await(service.shutdown());

        try (var connection = DriverManager.getConnection(
                "jdbc:sqlite:" + root.resolve(
                        "data/challenges/sell-challenges-keys.db"));
             var statement = connection.prepareStatement(
                     "UPDATE challenge_progress SET earned_cents = 1")) {
            assertEquals(1, statement.executeUpdate());
        }

        SQLiteChallengePhase3Service corrupted = service(root);
        assertEquals(
                ChallengePhase3State.FAILED,
                await(corrupted.start()).state());
        await(corrupted.shutdown());
    }

    @Test
    void cycleAndInitialSelectionRollbackTogetherAndRecoverAfterRestart()
            throws Exception {
        Path root = Files.createDirectory(
                temporaryDirectory.resolve("atomic-cycle-selection"));
        AtomicBoolean injected = new AtomicBoolean();
        ChallengeStoreFaultInjector fault = point -> {
            if (point == ChallengeStoreFaultInjector.FaultPoint
                    .AFTER_CYCLE_INSERT_BEFORE_SELECTION
                    && injected.compareAndSet(false, true)) {
                throw new java.sql.SQLException(
                        "Injected cycle/selection transaction fault.");
            }
        };
        SQLiteChallengePhase3Service faulted = service(root, fault);
        await(faulted.start());

        assertThrows(
                Exception.class,
                () -> await(faulted.installCycleWithSelection(
                        cycle(),
                        selection())));
        assertEquals(ChallengePhase3State.FAILED, faulted.state());
        await(faulted.shutdown());
        assertEquals(0L, scalarLong(root, """
                SELECT COUNT(*) FROM challenge_cycles
                """));
        assertEquals(0L, scalarLong(root, """
                SELECT COUNT(*) FROM challenge_selection_events
                """));

        SQLiteChallengePhase3Service recovered = service(root);
        assertEquals(
                ChallengePhase3State.READY,
                await(recovered.start()).state());
        assertEquals(
                ChallengePhase3Status.APPLIED,
                await(recovered.installCycleWithSelection(
                        cycle(),
                        selection())).status());
        assertTrue(await(recovered.effectiveSelection(
                cycle().cycleId(),
                COMPLETED_AT)).isPresent());
        await(recovered.shutdown());
    }

    @Test
    void preparedPlayerResetSurvivesRestartAndCompletesIdempotently()
            throws Exception {
        Path root = Files.createDirectory(
                temporaryDirectory.resolve("reset-intent-recovery"));
        SQLiteChallengePhase3Service service = service(root);
        await(service.start());
        install(service, 0L, 1L);
        CompletedSellOutboxEvent event = validEvent(
                1L,
                1L,
                250L,
                0L);
        await(service.consume(
                new CompletedSellStreamHead(DATABASE_ID, 1L),
                event));
        UUID resetId = UUID.randomUUID();
        assertEquals(
                ChallengePhase3Status.APPLIED,
                await(service.preparePlayerReset(
                        resetId,
                        event.receipt().playerId(),
                        new CompletedSellStreamHead(
                                DATABASE_ID,
                                1L))).status());
        assertEquals(1, await(service.pendingPlayerResets(10)).size());
        await(service.shutdown());

        SQLiteChallengePhase3Service restarted = service(root);
        await(restarted.start());
        assertEquals(
                resetId,
                await(restarted.pendingPlayerResets(10))
                        .getFirst()
                        .resetId());
        assertEquals(
                ChallengePhase3Status.APPLIED,
                await(restarted.completePlayerReset(
                        resetId,
                        event.receipt().playerId())).status());
        assertEquals(
                ChallengePhase3Status.ALREADY_APPLIED,
                await(restarted.completePlayerReset(
                        resetId,
                        event.receipt().playerId())).status());
        assertTrue(await(restarted.pendingPlayerResets(10)).isEmpty());
        assertEquals(
                0L,
                await(restarted.progress(
                        event.receipt().playerId(),
                        cycle().cycleId()))
                        .getFirst()
                        .earnedCents());
        assertTrue(await(restarted.integrityReport()).healthy());
        await(restarted.shutdown());
    }

    @Test
    void resetCutoffSuppressesBacklogButLaterReceiptsStillProgress()
            throws Exception {
        Path root = Files.createDirectory(
                temporaryDirectory.resolve("reset-source-cutoff"));
        SQLiteChallengePhase3Service service = service(root);
        await(service.start());
        install(service, 0L, 2L);
        UUID playerId = UUID.randomUUID();
        UUID resetId = UUID.randomUUID();
        CompletedSellStreamHead cutoffHead =
                new CompletedSellStreamHead(DATABASE_ID, 2L);

        assertEquals(
                ChallengePhase3Status.APPLIED,
                await(service.preparePlayerReset(
                        resetId,
                        playerId,
                        cutoffHead)).status());
        assertEquals(
                ChallengePhase3Status.ALREADY_APPLIED,
                await(service.preparePlayerReset(
                        resetId,
                        playerId,
                        cutoffHead)).status());
        assertEquals(
                ChallengePhase3Status.APPLIED,
                await(service.completePlayerReset(
                        resetId,
                        playerId)).status());

        var first = await(service.consume(
                cutoffHead,
                validEventAt(
                        1L,
                        1L,
                        playerId,
                        COMPLETED_AT,
                        100L,
                        0L)));
        assertEquals(ChallengeReceiptDisposition.NO_OP, first.disposition());
        assertEquals("PLAYER_RESET_CUTOFF", first.reasonCode());
        var second = await(service.consume(
                cutoffHead,
                validEventAt(
                        2L,
                        2L,
                        playerId,
                        COMPLETED_AT,
                        200L,
                        0L)));
        assertEquals(ChallengeReceiptDisposition.NO_OP, second.disposition());
        assertEquals(
                0L,
                await(service.progress(
                        playerId,
                        cycle().cycleId())).getFirst().earnedCents());

        var later = await(service.consume(
                new CompletedSellStreamHead(DATABASE_ID, 3L),
                validEventAt(
                        3L,
                        3L,
                        playerId,
                        COMPLETED_AT,
                        300L,
                        0L)));
        assertEquals(
                ChallengeReceiptDisposition.APPLIED,
                later.disposition());
        assertEquals(
                300L,
                await(service.progress(
                        playerId,
                        cycle().cycleId())).getFirst().earnedCents());
        assertTrue(await(service.integrityReport()).healthy());
        await(service.shutdown());
    }

    @Test
    void resetCompletionPreservesPostCutoffCreditsConsumedWhilePrepared()
            throws Exception {
        Path root = Files.createDirectory(
                temporaryDirectory.resolve("reset-post-cutoff-preserved"));
        SQLiteChallengePhase3Service service = service(root);
        await(service.start());
        install(service, 0L, 0L);
        UUID playerId = UUID.randomUUID();
        UUID resetId = UUID.randomUUID();
        CompletedSellStreamHead cutoffHead =
                new CompletedSellStreamHead(DATABASE_ID, 0L);
        assertEquals(
                ChallengePhase3Status.APPLIED,
                await(service.preparePlayerReset(
                        resetId,
                        playerId,
                        cutoffHead)).status());

        assertEquals(
                ChallengeReceiptDisposition.APPLIED,
                await(service.consume(
                        new CompletedSellStreamHead(DATABASE_ID, 1L),
                        validEventAt(
                                1L,
                                1L,
                                playerId,
                                COMPLETED_AT,
                                250L,
                                0L))).disposition());
        assertEquals(
                ChallengePhase3Status.APPLIED,
                await(service.completePlayerReset(
                        resetId,
                        playerId)).status());
        assertEquals(
                250L,
                await(service.progress(
                        playerId,
                        cycle().cycleId())).getFirst().earnedCents());
        assertEquals(250L, scalarLong(root, """
                SELECT preserved_post_cutoff_cents
                FROM challenge_player_reset_rows
                """));
        assertEquals(
                ChallengePhase3Status.CONFLICT,
                await(service.preparePlayerReset(
                        resetId,
                        playerId,
                        new CompletedSellStreamHead(
                                DATABASE_ID,
                                1L))).status());
        assertTrue(await(service.integrityReport()).healthy());
        await(service.shutdown());
    }

    @Test
    void trustedResetHeadMayRaceBehindConsumerWithoutFailingStream()
            throws Exception {
        Path root = Files.createDirectory(
                temporaryDirectory.resolve("reset-head-consumer-race"));
        SQLiteChallengePhase3Service service = service(root);
        await(service.start());
        install(service, 0L, 2L);
        UUID playerId = UUID.randomUUID();
        CompletedSellStreamHead currentHead =
                new CompletedSellStreamHead(DATABASE_ID, 2L);
        await(service.consume(
                currentHead,
                validEventAt(
                        1L,
                        1L,
                        playerId,
                        COMPLETED_AT,
                        100L,
                        0L)));
        await(service.consume(
                currentHead,
                validEventAt(
                        2L,
                        2L,
                        playerId,
                        COMPLETED_AT,
                        200L,
                        0L)));

        UUID resetId = UUID.randomUUID();
        assertEquals(
                ChallengePhase3Status.APPLIED,
                await(service.preparePlayerReset(
                        resetId,
                        playerId,
                        new CompletedSellStreamHead(
                                DATABASE_ID,
                                1L))).status());
        assertEquals(ChallengePhase3State.READY, service.state());
        assertEquals(
                ChallengePhase3Status.APPLIED,
                await(service.completePlayerReset(
                        resetId,
                        playerId)).status());
        assertEquals(
                200L,
                await(service.progress(
                        playerId,
                        cycle().cycleId())).getFirst().earnedCents());
        assertTrue(await(service.integrityReport()).healthy());
        await(service.shutdown());
    }

    @Test
    void completedResetIntentWithoutItsAtomicAuditFailsClosed()
            throws Exception {
        Path root = Files.createDirectory(
                temporaryDirectory.resolve("reset-intent-corruption"));
        SQLiteChallengePhase3Service service = service(root);
        await(service.start());
        UUID resetId = UUID.randomUUID();
        UUID playerId = UUID.randomUUID();
        await(service.bindSource(
                new CompletedSellStreamHead(DATABASE_ID, 0L),
                0L));
        await(service.preparePlayerReset(
                resetId,
                playerId,
                new CompletedSellStreamHead(DATABASE_ID, 0L)));
        await(service.shutdown());

        try (var connection = DriverManager.getConnection(
                "jdbc:sqlite:" + root.resolve(
                        "data/challenges/sell-challenges-keys.db"));
             var statement = connection.prepareStatement(
                     """
                     UPDATE challenge_player_reset_intents
                     SET state = 'COMPLETED', completion_cursor = 0,
                         completed_at_ms = created_at_ms
                     WHERE reset_id = ?
                     """)) {
            statement.setBytes(1, ChallengeSql.uuidBytes(resetId));
            assertEquals(1, statement.executeUpdate());
        }

        SQLiteChallengePhase3Service corrupted = service(root);
        assertEquals(
                ChallengePhase3State.FAILED,
                await(corrupted.start()).state());
        await(corrupted.shutdown());
    }

    @Test
    void cumulativeAndResetAuditOverflowAreQuarantinedLocally()
            throws Exception {
        Path root = Files.createDirectory(
                temporaryDirectory.resolve("overflow-localization"));
        SQLiteChallengePhase3Service service = service(root);
        await(service.start());
        ChallengeCycleSnapshot overflowCycle = new ChallengeCycleSnapshot(
                "daily-2026-07-30",
                4L,
                CYCLE_START,
                CYCLE_START.plus(Duration.ofDays(1)),
                hash(61),
                List.of(
                        new ChallengeSellDefinition(
                                "sell-stone-a",
                                100L,
                                10L,
                                List.of("minecraft:stone"),
                                hash(62)),
                        new ChallengeSellDefinition(
                                "sell-stone-b",
                                100L,
                                10L,
                                List.of("minecraft:stone"),
                                hash(63))));
        ChallengeSelectionEvent overflowSelection =
                new ChallengeSelectionEvent(
                        UUID.randomUUID(),
                        overflowCycle.cycleId(),
                        CYCLE_START,
                        List.of("sell-stone-a", "sell-stone-b"),
                        hash(64));
        await(service.installCycleWithSelection(
                overflowCycle,
                overflowSelection));
        CompletedSellStreamHead head =
                new CompletedSellStreamHead(DATABASE_ID, 1_026L);
        await(service.bindSource(head, 0L));
        UUID playerId = UUID.randomUUID();
        for (long sequence = 1L; sequence <= 1_024L; sequence++) {
            assertEquals(
                    ChallengeReceiptDisposition.APPLIED,
                    await(service.consume(
                            head,
                            validEventAt(
                                    sequence,
                                    sequence,
                                    playerId,
                                    COMPLETED_AT,
                                    MoneyAmount.HARD_MAX_CENTS,
                                    0L))).disposition());
        }
        assertEquals(
                ChallengeReceiptDisposition.QUARANTINED,
                await(service.consume(
                        head,
                        validEventAt(
                                1_025L,
                                1_025L,
                                playerId,
                                COMPLETED_AT,
                                MoneyAmount.HARD_MAX_CENTS,
                                0L))).disposition());
        assertEquals(
                ChallengeReceiptDisposition.APPLIED,
                await(service.consume(
                        head,
                        validEventAt(
                                1_026L,
                                1_026L,
                                playerId,
                                COMPLETED_AT,
                                1L,
                                0L))).disposition());
        assertEquals(1_026L, await(service.streamState())
                .orElseThrow()
                .cursor());
        assertEquals(ChallengePhase3State.READY, service.state());

        UUID resetId = UUID.randomUUID();
        assertEquals(
                ChallengePhase3Status.APPLIED,
                await(service.preparePlayerReset(
                        resetId,
                        playerId,
                        head)).status());
        assertEquals(
                ChallengePhase3Status.REJECTED,
                await(service.completePlayerReset(
                        resetId,
                        playerId)).status());
        assertEquals(ChallengePhase3State.READY, service.state());
        assertEquals(1, await(service.pendingPlayerResets(10)).size());
        assertTrue(await(service.integrityReport()).healthy());
        await(service.shutdown());
    }

    @Test
    void alteredSchemaObjectWithTheSameNameFailsExactManifestValidation()
            throws Exception {
        Path root = Files.createDirectory(
                temporaryDirectory.resolve("schema-manifest"));
        SQLiteChallengePhase3Service service = service(root);
        await(service.start());
        await(service.shutdown());

        try (var connection = DriverManager.getConnection(
                "jdbc:sqlite:" + root.resolve(
                        "data/challenges/sell-challenges-keys.db"))) {
            try (var drop = connection.prepareStatement(
                    "DROP TRIGGER challenge_stream_cursor_monotonic")) {
                drop.execute();
            }
            try (var create = connection.prepareStatement(
                    """
                    CREATE TRIGGER challenge_stream_cursor_monotonic
                    BEFORE UPDATE ON challenge_sell_stream_state
                    BEGIN
                        SELECT 1;
                    END
                    """)) {
                create.execute();
            }
        }

        SQLiteChallengePhase3Service altered = service(root);
        assertEquals(
                ChallengePhase3State.FAILED,
                await(altered.start()).state());
        await(altered.shutdown());
    }

    /*
     * The consumer reads one Money head per page and reuses it for every
     * consume in that page. A player reset reads its own, newer head and its
     * prepare can run on the single DB executor between two of those consumes.
     * It used to raise the shared watermark to that newer head, so the next
     * consume of the page saw "head below watermark" and failed the stream
     * durably, which then failed Challenges on every startup.
     */
    @Test
    void resetPreparedBetweenConsumesOfOnePageDoesNotFailTheStream()
            throws Exception {
        Path root = Files.createDirectory(
                temporaryDirectory.resolve("reset-mid-page-watermark"));
        SQLiteChallengePhase3Service service = service(root);
        await(service.start());
        CompletedSellStreamHead pageHead =
                new CompletedSellStreamHead(DATABASE_ID, 2L);
        install(service, 0L, 2L);
        UUID seller = UUID.randomUUID();
        UUID wiped = UUID.randomUUID();

        await(service.consume(
                pageHead,
                validEventAt(1L, 1L, seller, COMPLETED_AT, 100L, 0L)));
        UUID resetId = UUID.randomUUID();
        assertEquals(
                ChallengePhase3Status.APPLIED,
                await(service.preparePlayerReset(
                        resetId,
                        wiped,
                        new CompletedSellStreamHead(DATABASE_ID, 5L))).status());
        var second = await(service.consume(
                pageHead,
                validEventAt(2L, 2L, seller, COMPLETED_AT, 150L, 0L)));

        assertEquals(ChallengeReceiptDisposition.APPLIED, second.disposition());
        assertEquals(ChallengePhase3State.READY, service.state());
        var stream = await(service.streamState()).orElseThrow();
        assertEquals(ChallengePhase3State.READY, stream.state());
        assertEquals(2L, stream.cursor());
        assertEquals(2L, stream.sourceHighWatermark());
        assertEquals(5L, scalarLong(root, """
                SELECT outbox_cutoff FROM challenge_player_reset_intents
                """));
        assertEquals(
                ChallengePhase3Status.APPLIED,
                await(service.completePlayerReset(resetId, wiped)).status());
        assertTrue(await(service.integrityReport()).healthy());
        await(service.shutdown());

        SQLiteChallengePhase3Service restarted = service(root);
        assertEquals(ChallengePhase3State.READY, await(restarted.start()).state());
        assertEquals(
                ChallengePhase3State.READY,
                await(restarted.bindSource(
                        new CompletedSellStreamHead(DATABASE_ID, 5L),
                        0L)).state());
        assertEquals(
                250L,
                await(restarted.progress(seller, cycle().cycleId()))
                        .getFirst()
                        .earnedCents());
        await(restarted.shutdown());
    }

    @Test
    void startupBindStillRejectsMoneyRestoredBelowAResetCutoff()
            throws Exception {
        Path root = Files.createDirectory(
                temporaryDirectory.resolve("reset-cutoff-restore-guard"));
        SQLiteChallengePhase3Service service = service(root);
        await(service.start());
        install(service, 0L, 1L);
        await(service.preparePlayerReset(
                UUID.randomUUID(),
                UUID.randomUUID(),
                new CompletedSellStreamHead(DATABASE_ID, 4L)));
        await(service.shutdown());

        SQLiteChallengePhase3Service restored = service(root);
        await(restored.start());
        var stream = await(restored.bindSource(
                new CompletedSellStreamHead(DATABASE_ID, 3L),
                0L));
        assertEquals(ChallengePhase3State.FAILED, stream.state());
        assertEquals("SOURCE_HIGH_WATERMARK_REGRESSION", stream.failureCode());
        await(restored.shutdown());
    }

    @Test
    void benignWatermarkRegressionFailureIsReArmedOnlyWhenTheHeadCoversIt()
            throws Exception {
        Path root = Files.createDirectory(
                temporaryDirectory.resolve("rearm-watermark-regression"));
        SQLiteChallengePhase3Service service = service(root);
        await(service.start());
        install(service, 0L, 1L);
        UUID seller = UUID.randomUUID();
        await(service.consume(
                new CompletedSellStreamHead(DATABASE_ID, 1L),
                validEventAt(1L, 1L, seller, COMPLETED_AT, 100L, 0L)));
        await(service.shutdown());
        // The durable shape the old reset race left behind.
        failStreamDirectly(root, "SOURCE_HIGH_WATERMARK_REGRESSION", 3L);

        SQLiteChallengePhase3Service stillBehind = service(root);
        await(stillBehind.start());
        assertEquals(
                ChallengePhase3State.FAILED,
                await(stillBehind.bindSource(
                        new CompletedSellStreamHead(DATABASE_ID, 2L),
                        0L)).state());
        await(stillBehind.shutdown());

        SQLiteChallengePhase3Service recovered = service(root);
        await(recovered.start());
        var stream = await(recovered.bindSource(
                new CompletedSellStreamHead(DATABASE_ID, 4L),
                0L));
        assertEquals(ChallengePhase3State.READY, stream.state());
        assertEquals("", stream.failureCode());
        assertEquals(1L, stream.cursor());
        assertEquals(4L, stream.sourceHighWatermark());
        assertEquals(
                ChallengeReceiptDisposition.APPLIED,
                await(recovered.consume(
                        new CompletedSellStreamHead(DATABASE_ID, 4L),
                        validEventAt(2L, 2L, seller, COMPLETED_AT, 50L, 0L)))
                        .disposition());
        assertTrue(await(recovered.integrityReport()).healthy());
        await(recovered.shutdown());
    }

    @Test
    void otherStreamFailuresAreNeverReArmed() throws Exception {
        Path root = Files.createDirectory(
                temporaryDirectory.resolve("no-rearm-other-failure"));
        SQLiteChallengePhase3Service service = service(root);
        await(service.start());
        install(service, 0L, 1L);
        await(service.shutdown());
        failStreamDirectly(root, "SOURCE_SEQUENCE_GAP", 1L);

        SQLiteChallengePhase3Service restarted = service(root);
        await(restarted.start());
        var stream = await(restarted.bindSource(
                new CompletedSellStreamHead(DATABASE_ID, 9L),
                0L));
        assertEquals(ChallengePhase3State.FAILED, stream.state());
        assertEquals("SOURCE_SEQUENCE_GAP", stream.failureCode());
        await(restarted.shutdown());
    }

    @Test
    void preparedResetIntentBlocksNewClaimsInTheStore() throws Exception {
        Path root = Files.createDirectory(
                temporaryDirectory.resolve("claim-blocked-by-reset"));
        SQLiteChallengePhase3Service service = service(root);
        await(service.start());
        install(service, 0L, 1L);
        CompletedSellOutboxEvent event = validEvent(1L, 1L, 250L, 0L);
        CompletedSellStreamHead head =
                new CompletedSellStreamHead(DATABASE_ID, 1L);
        await(service.consume(head, event));
        UUID playerId = event.receipt().playerId();
        UUID resetId = UUID.randomUUID();
        assertEquals(
                ChallengePhase3Status.APPLIED,
                await(service.preparePlayerReset(resetId, playerId, head))
                        .status());

        var blocked = await(service.prepareClaim(new ChallengeClaimRequest(
                UUID.randomUUID(),
                playerId,
                cycle().cycleId(),
                "sell-stone",
                10L,
                hash(51))));
        assertEquals(ChallengePhase3Status.REJECTED, blocked.status());
        assertEquals("PLAYER_RESET_IN_FLIGHT", blocked.failureCode());
        assertTrue(await(service.pendingClaims(10)).isEmpty());

        assertEquals(
                ChallengePhase3Status.APPLIED,
                await(service.completePlayerReset(resetId, playerId)).status());
        assertTrue(await(service.integrityReport()).healthy());
        await(service.shutdown());
    }

    private void failStreamDirectly(
            Path root,
            String failureCode,
            long highWatermark
    ) throws Exception {
        try (var connection = DriverManager.getConnection(
                "jdbc:sqlite:" + root.resolve(
                        "data/challenges/sell-challenges-keys.db"));
             var statement = connection.prepareStatement(
                     """
                     UPDATE challenge_sell_stream_state
                     SET state = 'FAILED', failure_code = ?,
                         source_high_watermark = ?
                     WHERE singleton = 1
                     """)) {
            statement.setString(1, failureCode);
            statement.setLong(2, highWatermark);
            assertEquals(1, statement.executeUpdate());
        }
    }

    private void install(
            SQLiteChallengePhase3Service service,
            long activationCutoff,
            long highWatermark
    ) throws Exception {
        await(service.installCycle(cycle()));
        await(service.appendSelection(selection()));
        await(service.bindSource(
                new CompletedSellStreamHead(DATABASE_ID, highWatermark),
                activationCutoff));
    }

    private ChallengeCycleSnapshot cycle() {
        return new ChallengeCycleSnapshot(
                "daily-2026-07-30",
                4L,
                CYCLE_START,
                CYCLE_START.plus(Duration.ofDays(1)),
                hash(11),
                List.of(new ChallengeSellDefinition(
                        "sell-stone",
                        100L,
                        10L,
                        List.of("minecraft:stone"),
                        hash(12))));
    }

    private ChallengeSelectionEvent selection() {
        return new ChallengeSelectionEvent(
                UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"),
                "daily-2026-07-30",
                CYCLE_START,
                List.of("sell-stone"),
                hash(13));
    }

    private CompletedSellOutboxEvent validEvent(
            long outboxSequence,
            long receiptSequence,
            long stoneSubtotal,
            long dirtSubtotal
    ) {
        return validEventAt(
                outboxSequence,
                receiptSequence,
                UUID.randomUUID(),
                COMPLETED_AT,
                stoneSubtotal,
                dirtSubtotal);
    }

    private CompletedSellOutboxEvent validEventAt(
            long outboxSequence,
            long receiptSequence,
            UUID playerId,
            Instant completedAt,
            long stoneSubtotal,
            long dirtSubtotal
    ) {
        UUID saleId = UUID.randomUUID();
        UUID receiptId = UUID.randomUUID();
        List<CompletedSellReceipt.Line> lines = new java.util.ArrayList<>();
        if (dirtSubtotal > 0L) {
            lines.add(new CompletedSellReceipt.Line(
                    "minecraft:dirt",
                    1L,
                    MoneyAmount.ofCents(dirtSubtotal)));
        }
        if (stoneSubtotal > 0L) {
            lines.add(new CompletedSellReceipt.Line(
                    "minecraft:stone",
                    5L,
                    MoneyAmount.ofCents(stoneSubtotal)));
        }
        CompletedSellReceipt provisional = new CompletedSellReceipt(
                receiptSequence,
                saleId,
                receiptId,
                saleId,
                playerId,
                MoneyAmount.ofCents(Math.addExact(stoneSubtotal, dirtSubtotal)),
                lines,
                hash(21),
                "ab".repeat(32),
                completedAt,
                hash(22));
        ChallengePayloadCodec codec = new ChallengePayloadCodec();
        byte[] receiptHash = codec.sha256(codec.receiptCanonical(provisional));
        return new CompletedSellOutboxEvent(
                outboxSequence,
                UUID.randomUUID(),
                new CompletedSellReceipt(
                        receiptSequence,
                        saleId,
                        receiptId,
                        saleId,
                        playerId,
                        provisional.total(),
                        lines,
                        hash(21),
                        "ab".repeat(32),
                        completedAt,
                        receiptHash));
    }

    private CompletedSellOutboxEvent withReceiptHash(
            CompletedSellOutboxEvent event,
            byte[] receiptHash
    ) {
        CompletedSellReceipt receipt = event.receipt();
        return new CompletedSellOutboxEvent(
                event.sequence(),
                event.eventId(),
                new CompletedSellReceipt(
                        receipt.sequence(),
                        receipt.saleId(),
                        receipt.receiptId(),
                        receipt.moneyOperationId(),
                        receipt.playerId(),
                        receipt.total(),
                        receipt.lines(),
                        receipt.itemManifestSha256(),
                        receipt.priceCatalogFingerprint(),
                        receipt.completedAt(),
                        receiptHash));
    }

    private SQLiteChallengePhase3Service service(Path root) {
        return service(root, ChallengeStoreFaultInjector.NONE);
    }

    private SQLiteChallengePhase3Service service(
            Path root,
            ChallengeStoreFaultInjector faultInjector
    ) {
        return service(root, CONFIG, faultInjector);
    }

    private SQLiteChallengePhase3Service service(
            Path root,
            ChallengePhase3Config config,
            ChallengeStoreFaultInjector faultInjector
    ) {
        return new SQLiteChallengePhase3Service(
                root,
                config,
                LOGGER,
                CLOCK,
                faultInjector);
    }

    private long scalarLong(Path root, String sql) throws Exception {
        try (var connection = DriverManager.getConnection(
                "jdbc:sqlite:" + root.resolve("data/challenges/sell-challenges-keys.db"));
             var statement = connection.prepareStatement(sql);
             var result = statement.executeQuery()) {
            assertTrue(result.next());
            return result.getLong(1);
        }
    }

    private static byte[] hash(int value) {
        byte[] hash = new byte[32];
        Arrays.fill(hash, (byte) value);
        return hash;
    }

    private static CompletableFuture<ChallengeMutationResult> resetPlayer(
            SQLiteChallengePhase3Service service,
            UUID playerId
    ) {
        UUID resetId = UUID.randomUUID();
        return service.streamState().thenCompose(state ->
                service.preparePlayerReset(
                        resetId,
                        playerId,
                        new CompletedSellStreamHead(
                                state.orElseThrow().sourceDatabaseId(),
                                state.orElseThrow().sourceHighWatermark())))
                .thenCompose(prepared ->
                        prepared.status() == ChallengePhase3Status.APPLIED
                                || prepared.status()
                                == ChallengePhase3Status.ALREADY_APPLIED
                                ? service.completePlayerReset(
                                resetId,
                                playerId)
                                : CompletableFuture.completedFuture(prepared));
    }

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(15, TimeUnit.SECONDS);
    }
}
