package com.shotzok.challenges.phase3;

import com.shotzok.economy.sell.CompletedSellOutboxEvent;
import com.shotzok.economy.sell.CompletedSellStreamHead;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;

/**
 * Isolated durable Phase 3 boundary. Implementations must serialize all JDBC
 * work and must never mutate the source Money/sell database.
 */
public interface ChallengePhase3Service {
    CompletableFuture<ChallengeStartupResult> start();

    ChallengePhase3State state();

    CompletableFuture<ChallengeStreamStateSnapshot> bindSource(
            CompletedSellStreamHead sourceHead,
            long activationCutoff);

    CompletableFuture<Optional<ChallengeStreamStateSnapshot>> streamState();

    CompletableFuture<ChallengeMutationResult> installCycle(
            ChallengeCycleSnapshot cycle);

    CompletableFuture<ChallengeMutationResult> installCycleWithSelection(
            ChallengeCycleSnapshot cycle,
            ChallengeSelectionEvent selection);

    CompletableFuture<Optional<ChallengeCycleSnapshot>> cycle(String cycleId);

    CompletableFuture<Optional<ChallengeCycleSnapshot>> cycleAt(Instant timestamp);

    CompletableFuture<ChallengeMutationResult> appendSelection(
            ChallengeSelectionEvent selection);

    CompletableFuture<Optional<ChallengeSelectionEvent>> effectiveSelection(
            String cycleId,
            Instant timestamp);

    CompletableFuture<ChallengeMutationResult> setPin(
            UUID playerId,
            String cycleId,
            Optional<String> definitionId);

    CompletableFuture<ChallengeMutationResult> preparePlayerReset(
            UUID resetId,
            UUID playerId,
            CompletedSellStreamHead sourceHead);

    CompletableFuture<ChallengeMutationResult> completePlayerReset(
            UUID resetId,
            UUID playerId);

    CompletableFuture<List<ChallengePlayerResetSnapshot>> pendingPlayerResets(
            int limit);

    CompletableFuture<ChallengeReceiptDecision> consume(
            CompletedSellStreamHead sourceHead,
            CompletedSellOutboxEvent event);

    CompletableFuture<Optional<ChallengeReceiptDecision>> decision(long outboxSequence);

    CompletableFuture<List<ChallengeProgressSnapshot>> progress(
            UUID playerId,
            String cycleId);

    CompletableFuture<List<ChallengeProgressSnapshot>> claimableProgress(
            UUID playerId,
            int limit);

    CompletableFuture<ChallengeClaimResult> prepareClaim(ChallengeClaimRequest request);

    CompletableFuture<ChallengeClaimResult> acknowledgeClaim(
            ChallengeClaimAcknowledgement acknowledgement);

    CompletableFuture<Optional<ChallengeClaimSnapshot>> claim(UUID claimId);

    CompletableFuture<Optional<ChallengeClaimSnapshot>> latestAcknowledgedClaim(
            UUID playerId);

    CompletableFuture<List<ChallengeClaimSnapshot>> pendingClaims(int limit);

    CompletableFuture<List<ChallengeClaimSnapshot>> pendingClaims(
            UUID playerId,
            int limit);

    CompletableFuture<ChallengeIntegrityReport> integrityReport();

    CompletableFuture<ChallengeShutdownReport> shutdown();

    /**
     * Shutdown-only bounded barrier used by Paper's disable lifecycle.
     * Runtime request paths must continue using non-blocking futures.
     */
    ChallengeShutdownReport shutdownAndAwait();
}
