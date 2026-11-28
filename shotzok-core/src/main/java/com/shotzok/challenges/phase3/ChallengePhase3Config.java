package com.shotzok.challenges.phase3;

public record ChallengePhase3Config(
        int busyTimeoutMillis,
        int queueCapacity,
        int shutdownTimeoutMillis,
        int backupRetentionCount
) {
    public ChallengePhase3Config {
        if (busyTimeoutMillis < 100 || busyTimeoutMillis > 60_000) {
            throw new IllegalArgumentException(
                    "Challenge database busy timeout must be between 100 and 60000 milliseconds.");
        }
        if (queueCapacity < 16 || queueCapacity > 100_000) {
            throw new IllegalArgumentException(
                    "Challenge executor queue capacity must be between 16 and 100000.");
        }
        if (shutdownTimeoutMillis < busyTimeoutMillis + 1_000
                || shutdownTimeoutMillis > 120_000) {
            throw new IllegalArgumentException(
                    "Challenge shutdown timeout must exceed busy timeout by at least 1000 milliseconds.");
        }
        if (backupRetentionCount < 1 || backupRetentionCount > 100) {
            throw new IllegalArgumentException(
                    "Challenge backup retention must be between 1 and 100.");
        }
    }

    public static ChallengePhase3Config defaults() {
        return new ChallengePhase3Config(5_000, 1_024, 10_000, 5);
    }
}
