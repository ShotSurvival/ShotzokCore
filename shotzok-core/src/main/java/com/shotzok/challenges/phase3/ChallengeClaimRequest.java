package com.shotzok.challenges.phase3;

import java.util.UUID;

public record ChallengeClaimRequest(
        UUID claimId,
        UUID playerId,
        String cycleId,
        String definitionId,
        long adjustedXp,
        byte[] adjustmentSha256
) {
    public ChallengeClaimRequest {
        claimId = ChallengePhase3Validation.uuid(claimId, "claimId");
        playerId = ChallengePhase3Validation.uuid(playerId, "playerId");
        cycleId = ChallengePhase3Validation.identifier(cycleId, "Challenge cycle ID");
        definitionId = ChallengePhase3Validation.identifier(
                definitionId,
                "Challenge definition ID");
        if (adjustedXp <= 0L) {
            throw new IllegalArgumentException("Adjusted Challenge XP must be positive.");
        }
        adjustmentSha256 = ChallengePhase3Validation.hash(
                adjustmentSha256,
                "Challenge XP adjustment hash");
    }

    @Override
    public byte[] adjustmentSha256() {
        return adjustmentSha256.clone();
    }
}
