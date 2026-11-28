package com.shotzok.challenges.phase3;

import java.util.Optional;

public record ChallengeClaimResult(
        ChallengePhase3Status status,
        Optional<ChallengeClaimSnapshot> claim,
        String failureCode
) {
    public ChallengeClaimResult {
        if (status == null) {
            throw new IllegalArgumentException("Challenge claim status is required.");
        }
        claim = claim == null ? Optional.empty() : claim;
        failureCode = ChallengePhase3Validation.failureCode(failureCode);
    }
}
