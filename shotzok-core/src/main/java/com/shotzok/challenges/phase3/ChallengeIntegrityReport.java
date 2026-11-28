package com.shotzok.challenges.phase3;

import java.time.Instant;
import java.util.List;

public record ChallengeIntegrityReport(
        boolean healthy,
        List<String> violations,
        Instant checkedAt
) {
    public ChallengeIntegrityReport {
        violations = List.copyOf(violations);
        checkedAt = ChallengePhase3Validation.timestamp(
                checkedAt,
                "Challenge integrity timestamp");
        if (healthy == !violations.isEmpty()) {
            throw new IllegalArgumentException("Challenge integrity result is inconsistent.");
        }
    }
}
