package com.shotzok.challenges.phase3;

import java.util.UUID;

public record ChallengeClaimAcknowledgement(
        UUID claimId,
        UUID awardOperationId,
        long awardSequence,
        byte[] awardChainSha256,
        byte[] awardReceiptSha256
) {
    public ChallengeClaimAcknowledgement {
        claimId = ChallengePhase3Validation.uuid(claimId, "claimId");
        awardOperationId = ChallengePhase3Validation.uuid(
                awardOperationId,
                "awardOperationId");
        if (awardSequence <= 0L) {
            throw new IllegalArgumentException("Challenge XP award sequence must be positive.");
        }
        awardChainSha256 = ChallengePhase3Validation.hash(
                awardChainSha256,
                "Challenge XP award chain hash");
        awardReceiptSha256 = ChallengePhase3Validation.hash(
                awardReceiptSha256,
                "Challenge XP award receipt hash");
    }

    @Override
    public byte[] awardChainSha256() {
        return awardChainSha256.clone();
    }

    @Override
    public byte[] awardReceiptSha256() {
        return awardReceiptSha256.clone();
    }
}
