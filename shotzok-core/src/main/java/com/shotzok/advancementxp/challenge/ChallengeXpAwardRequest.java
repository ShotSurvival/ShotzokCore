package com.shotzok.advancementxp.challenge;

import java.util.Objects;
import java.util.UUID;

public record ChallengeXpAwardRequest(
        UUID operationId,
        UUID playerId,
        long awardSequence,
        byte[] previousChainSha256,
        byte[] awardChainSha256,
        long adjustedXp
) {
    public ChallengeXpAwardRequest {
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(playerId, "playerId");
        if (awardSequence <= 0L || adjustedXp <= 0L) {
            throw new IllegalArgumentException(
                    "Challenge XP award quantities must be positive.");
        }
        previousChainSha256 = hash(
                previousChainSha256,
                "previousChainSha256");
        awardChainSha256 = hash(awardChainSha256, "awardChainSha256");
    }

    @Override
    public byte[] previousChainSha256() {
        return previousChainSha256.clone();
    }

    @Override
    public byte[] awardChainSha256() {
        return awardChainSha256.clone();
    }

    private static byte[] hash(byte[] value, String name) {
        Objects.requireNonNull(value, name);
        if (value.length != 32) {
            throw new IllegalArgumentException(name + " must be SHA-256.");
        }
        return value.clone();
    }
}
