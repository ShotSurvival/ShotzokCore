package com.shotzok.challenges.phase3;

public record ChallengeShutdownReport(
        ChallengePhase3State state,
        long acceptedOperations,
        long completedOperations,
        long rejectedOperations,
        boolean forced
) {
    public ChallengeShutdownReport {
        if (state != ChallengePhase3State.CLOSED
                || acceptedOperations < 0L
                || completedOperations < 0L
                || rejectedOperations < 0L
                || completedOperations > acceptedOperations) {
            throw new IllegalArgumentException("Invalid Challenge shutdown report.");
        }
    }
}
