package com.shotzok.challenges.phase3;

import java.nio.file.Path;
import java.util.Optional;

public record ChallengeStartupResult(
        ChallengePhase3State state,
        Path databasePath,
        Optional<ChallengeIntegrityReport> integrity,
        String failureCode
) {
    public ChallengeStartupResult {
        if (state != ChallengePhase3State.READY && state != ChallengePhase3State.FAILED) {
            throw new IllegalArgumentException("Invalid Challenge startup state.");
        }
        databasePath = databasePath.toAbsolutePath().normalize();
        integrity = integrity == null ? Optional.empty() : integrity;
        failureCode = ChallengePhase3Validation.failureCode(failureCode);
    }
}
