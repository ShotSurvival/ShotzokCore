package com.shotzok.challenges.phase3;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Durable coordination record for the cross-store AdvancementXP/Challenge
 * player reset saga.
 */
public record ChallengePlayerResetSnapshot(
        UUID resetId,
        UUID playerId,
        String sourceDatabaseId,
        long outboxCutoff,
        boolean completed,
        Instant createdAt,
        Optional<Instant> completedAt
) {
    public ChallengePlayerResetSnapshot {
        resetId = ChallengePhase3Validation.uuid(resetId, "resetId");
        playerId = ChallengePhase3Validation.uuid(playerId, "playerId");
        if (sourceDatabaseId == null
                || !sourceDatabaseId.matches("[0-9a-f]{32}")) {
            throw new IllegalArgumentException(
                    "Challenge player reset source database ID is invalid.");
        }
        if (outboxCutoff < 0L) {
            throw new IllegalArgumentException(
                    "Challenge player reset outbox cutoff cannot be negative.");
        }
        createdAt = ChallengePhase3Validation.timestamp(
                createdAt,
                "Challenge player reset creation timestamp");
        completedAt = completedAt == null ? Optional.empty() : completedAt;
        completedAt.ifPresent(value -> ChallengePhase3Validation.timestamp(
                value,
                "Challenge player reset completion timestamp"));
        if (completed != completedAt.isPresent()) {
            throw new IllegalArgumentException(
                    "Challenge player reset completion state is inconsistent.");
        }
    }
}
