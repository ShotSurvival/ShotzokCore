package com.shotzok.challenges.phase3;

import java.util.Optional;

public record ChallengeStreamStateSnapshot(
        String sourceDatabaseId,
        long activationCutoff,
        long cursor,
        long sourceHighWatermark,
        ChallengePhase3State state,
        String failureCode
) {
    public ChallengeStreamStateSnapshot {
        if (sourceDatabaseId == null || !sourceDatabaseId.matches("[0-9a-f]{32}")) {
            throw new IllegalArgumentException("Challenge source database ID is invalid.");
        }
        if (activationCutoff < 0L
                || cursor < activationCutoff
                || sourceHighWatermark < cursor) {
            throw new IllegalArgumentException("Challenge source stream positions are invalid.");
        }
        if (state != ChallengePhase3State.READY && state != ChallengePhase3State.FAILED) {
            throw new IllegalArgumentException("Challenge persisted stream state is invalid.");
        }
        failureCode = ChallengePhase3Validation.failureCode(failureCode);
        if ((state == ChallengePhase3State.FAILED) != !failureCode.isBlank()) {
            throw new IllegalArgumentException("Challenge stream failure state is invalid.");
        }
    }

    public Optional<String> failure() {
        return failureCode.isBlank() ? Optional.empty() : Optional.of(failureCode);
    }
}
