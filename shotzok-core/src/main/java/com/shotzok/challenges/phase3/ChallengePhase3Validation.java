package com.shotzok.challenges.phase3;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

final class ChallengePhase3Validation {
    private ChallengePhase3Validation() {
    }

    static String identifier(String value, String description) {
        Objects.requireNonNull(value, description);
        if (!value.matches("[a-z0-9][a-z0-9_.:-]{0,95}")) {
            throw new IllegalArgumentException("Invalid " + description + ".");
        }
        return value;
    }

    static byte[] hash(byte[] value, String description) {
        byte[] copy = Objects.requireNonNull(value, description).clone();
        if (copy.length != 32) {
            throw new IllegalArgumentException(description + " must be SHA-256.");
        }
        return copy;
    }

    static Instant timestamp(Instant value, String description) {
        Objects.requireNonNull(value, description);
        if (value.isBefore(Instant.EPOCH)) {
            throw new IllegalArgumentException("Invalid " + description + ".");
        }
        return value;
    }

    static UUID uuid(UUID value, String description) {
        return Objects.requireNonNull(value, description);
    }

    static String failureCode(String value) {
        String safe = value == null ? "" : value;
        if (safe.length() > 128 || safe.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid Challenge failure code.");
        }
        return safe;
    }
}
