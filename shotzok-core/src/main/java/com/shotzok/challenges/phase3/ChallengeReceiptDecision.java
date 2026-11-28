package com.shotzok.challenges.phase3;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public record ChallengeReceiptDecision(
        long outboxSequence,
        UUID eventId,
        UUID saleId,
        ChallengeReceiptDisposition disposition,
        Optional<String> cycleId,
        List<ChallengeDecisionCredit> credits,
        String reasonCode,
        Instant decidedAt,
        boolean replay
) {
    public ChallengeReceiptDecision {
        if (outboxSequence <= 0L) {
            throw new IllegalArgumentException("Challenge decision sequence must be positive.");
        }
        eventId = ChallengePhase3Validation.uuid(eventId, "eventId");
        saleId = ChallengePhase3Validation.uuid(saleId, "saleId");
        if (disposition == null) {
            throw new IllegalArgumentException("Challenge receipt disposition is required.");
        }
        cycleId = cycleId == null ? Optional.empty() : cycleId;
        cycleId.ifPresent(value ->
                ChallengePhase3Validation.identifier(value, "Challenge cycle ID"));
        credits = List.copyOf(credits);
        if ((disposition == ChallengeReceiptDisposition.APPLIED) != !credits.isEmpty()) {
            throw new IllegalArgumentException(
                    "Only applied Challenge decisions may contain positive credits.");
        }
        reasonCode = ChallengePhase3Validation.failureCode(reasonCode);
        decidedAt = ChallengePhase3Validation.timestamp(decidedAt, "Challenge decision timestamp");
    }
}
