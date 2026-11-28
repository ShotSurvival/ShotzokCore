package com.shotzok.challenges.phase3;

public record ChallengeDecisionCredit(
        String definitionId,
        long creditedCents,
        long earnedBeforeCents,
        long earnedAfterCents
) {
    public ChallengeDecisionCredit {
        definitionId = ChallengePhase3Validation.identifier(
                definitionId,
                "Challenge definition ID");
        if (creditedCents <= 0L
                || earnedBeforeCents < 0L
                || earnedAfterCents < earnedBeforeCents
                || Math.subtractExact(earnedAfterCents, earnedBeforeCents)
                != creditedCents) {
            throw new IllegalArgumentException("Invalid Challenge receipt credit.");
        }
    }
}
