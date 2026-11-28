package com.shotzok.challenges.phase3;

import java.util.UUID;

public record ChallengeProgressSnapshot(
        UUID playerId,
        String cycleId,
        String definitionId,
        long earnedCents,
        long progressCents,
        long targetCents,
        long claimedRuns,
        long claimableRuns,
        boolean pinned,
        long revision
) {
    public ChallengeProgressSnapshot {
        playerId = ChallengePhase3Validation.uuid(playerId, "playerId");
        cycleId = ChallengePhase3Validation.identifier(cycleId, "Challenge cycle ID");
        definitionId = ChallengePhase3Validation.identifier(
                definitionId,
                "Challenge definition ID");
        if (earnedCents < 0L
                || progressCents < 0L
                || targetCents <= 0L
                || progressCents > targetCents
                || claimedRuns < 0L
                || claimableRuns < 0L
                || revision < 0L) {
            throw new IllegalArgumentException("Invalid Challenge progress snapshot.");
        }
    }

    public boolean ready() {
        return claimableRuns > 0L;
    }
}
