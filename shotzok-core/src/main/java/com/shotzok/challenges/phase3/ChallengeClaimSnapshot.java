package com.shotzok.challenges.phase3;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public record ChallengeClaimSnapshot(
        UUID claimId,
        UUID playerId,
        String cycleId,
        String definitionId,
        long claimedRun,
        long awardSequence,
        byte[] previousAwardChainSha256,
        byte[] awardChainSha256,
        long baseXp,
        long adjustedXp,
        ChallengeClaimState state,
        Optional<UUID> awardOperationId,
        Optional<byte[]> awardReceiptSha256,
        Instant preparedAt,
        Optional<Instant> acknowledgedAt
) {
    public ChallengeClaimSnapshot {
        claimId = ChallengePhase3Validation.uuid(claimId, "claimId");
        playerId = ChallengePhase3Validation.uuid(playerId, "playerId");
        cycleId = ChallengePhase3Validation.identifier(cycleId, "Challenge cycle ID");
        definitionId = ChallengePhase3Validation.identifier(
                definitionId,
                "Challenge definition ID");
        if (claimedRun <= 0L || awardSequence <= 0L || baseXp <= 0L || adjustedXp <= 0L) {
            throw new IllegalArgumentException("Invalid Challenge claim quantities.");
        }
        previousAwardChainSha256 = ChallengePhase3Validation.hash(
                previousAwardChainSha256,
                "Previous Challenge XP award chain hash");
        awardChainSha256 = ChallengePhase3Validation.hash(
                awardChainSha256,
                "Challenge XP award chain hash");
        if (state == null) {
            throw new IllegalArgumentException("Challenge claim state is required.");
        }
        awardOperationId = awardOperationId == null ? Optional.empty() : awardOperationId;
        awardReceiptSha256 = awardReceiptSha256 == null
                ? Optional.empty()
                : awardReceiptSha256.map(value ->
                ChallengePhase3Validation.hash(value, "Challenge XP award receipt hash"));
        preparedAt = ChallengePhase3Validation.timestamp(
                preparedAt,
                "Challenge claim preparation timestamp");
        acknowledgedAt = acknowledgedAt == null ? Optional.empty() : acknowledgedAt;
        acknowledgedAt.ifPresent(value ->
                ChallengePhase3Validation.timestamp(value, "Challenge claim acknowledgement"));
        boolean acknowledged = state == ChallengeClaimState.ACKED;
        if (acknowledged != (awardOperationId.isPresent()
                && awardReceiptSha256.isPresent()
                && acknowledgedAt.isPresent())) {
            throw new IllegalArgumentException("Challenge claim acknowledgement state is invalid.");
        }
    }

    @Override
    public byte[] previousAwardChainSha256() {
        return previousAwardChainSha256.clone();
    }

    @Override
    public byte[] awardChainSha256() {
        return awardChainSha256.clone();
    }

    @Override
    public Optional<byte[]> awardReceiptSha256() {
        return awardReceiptSha256.map(byte[]::clone);
    }
}
