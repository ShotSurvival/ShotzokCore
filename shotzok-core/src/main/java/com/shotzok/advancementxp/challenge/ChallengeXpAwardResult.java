package com.shotzok.advancementxp.challenge;

import com.shotzok.advancementxp.service.LevelChangeResult;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

public record ChallengeXpAwardResult(
        ChallengeXpAwardStatus status,
        UUID operationId,
        long awardSequence,
        byte[] awardChainSha256,
        Optional<byte[]> awardReceiptSha256,
        Optional<LevelChangeResult> levelChange,
        String failureCode
) {
    public ChallengeXpAwardResult {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(operationId, "operationId");
        if (awardSequence <= 0L) {
            throw new IllegalArgumentException(
                    "Challenge XP award sequence must be positive.");
        }
        Objects.requireNonNull(awardChainSha256, "awardChainSha256");
        if (awardChainSha256.length != 32) {
            throw new IllegalArgumentException(
                    "Challenge XP award chain must be SHA-256.");
        }
        awardChainSha256 = awardChainSha256.clone();
        awardReceiptSha256 = awardReceiptSha256 == null
                ? Optional.empty()
                : awardReceiptSha256.map(value -> {
                    if (value.length != 32) {
                        throw new IllegalArgumentException(
                                "Challenge XP award receipt must be SHA-256.");
                    }
                    return value.clone();
                });
        levelChange = levelChange == null ? Optional.empty() : levelChange;
        failureCode = failureCode == null ? "" : failureCode;
        if (failureCode.length() > 128) {
            throw new IllegalArgumentException(
                    "Challenge XP award failure code is too long.");
        }
        boolean successful = status == ChallengeXpAwardStatus.APPLIED
                || status == ChallengeXpAwardStatus.ALREADY_APPLIED;
        if (successful != awardReceiptSha256.isPresent()) {
            throw new IllegalArgumentException(
                    "Challenge XP award result proof is inconsistent.");
        }
        if (status != ChallengeXpAwardStatus.APPLIED
                && levelChange.isPresent()) {
            throw new IllegalArgumentException(
                    "Only an applied legacy award may contain a level change.");
        }
    }

    @Override
    public byte[] awardChainSha256() {
        return awardChainSha256.clone();
    }

    @Override
    public Optional<byte[]> awardReceiptSha256() {
        return awardReceiptSha256.map(byte[]::clone);
    }
}
