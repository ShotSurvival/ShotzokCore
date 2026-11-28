package com.shotzok.challenges.phase3;

public record ChallengeMutationResult(
        ChallengePhase3Status status,
        String failureCode
) {
    public ChallengeMutationResult {
        if (status == null) {
            throw new IllegalArgumentException("Challenge mutation status is required.");
        }
        failureCode = ChallengePhase3Validation.failureCode(failureCode);
    }
}
