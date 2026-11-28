package com.shotzok.advancementxp.challenge;

import java.util.Objects;
import java.util.UUID;

/**
 * Latest Challenge-side acknowledgement that must exactly match the durable
 * proof stored with AdvancementXP player data.
 */
public record ChallengeXpAwardExpectation(
        long awardSequence,
        byte[] awardChainSha256,
        UUID operationId,
        byte[] awardReceiptSha256
) {
    public ChallengeXpAwardExpectation {
        if (awardSequence <= 0L) {
            throw new IllegalArgumentException(
                    "Challenge XP expectation sequence must be positive.");
        }
        awardChainSha256 = hash(awardChainSha256, "awardChainSha256");
        operationId = Objects.requireNonNull(operationId, "operationId");
        awardReceiptSha256 = hash(
                awardReceiptSha256,
                "awardReceiptSha256");
    }

    @Override
    public byte[] awardChainSha256() {
        return awardChainSha256.clone();
    }

    @Override
    public byte[] awardReceiptSha256() {
        return awardReceiptSha256.clone();
    }

    private static byte[] hash(byte[] value, String name) {
        Objects.requireNonNull(value, name);
        if (value.length != 32) {
            throw new IllegalArgumentException(name + " must be SHA-256.");
        }
        return value.clone();
    }
}
