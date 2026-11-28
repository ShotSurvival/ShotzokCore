package com.shotzok.challenges.phase3;

import com.shotzok.economy.money.MoneyAmount;

public record ChallengeSellDefinition(
        String definitionId,
        long targetCents,
        long baseXp,
        java.util.List<String> materialKeys,
        byte[] definitionSha256
) {
    public ChallengeSellDefinition {
        definitionId = ChallengePhase3Validation.identifier(
                definitionId,
                "Challenge definition ID");
        if (targetCents <= 0L
                || targetCents > MoneyAmount.HARD_MAX_CENTS
                || baseXp <= 0L
                || baseXp > 1_000_000_000L) {
            throw new IllegalArgumentException(
                    "Challenge target Money or base XP is outside the supported range.");
        }
        materialKeys = java.util.List.copyOf(materialKeys);
        if (materialKeys.isEmpty()) {
            throw new IllegalArgumentException(
                    "A sell Challenge definition must contain at least one material.");
        }
        java.util.Set<String> unique = new java.util.HashSet<>();
        String previous = null;
        for (String materialKey : materialKeys) {
            if (materialKey == null
                    || !materialKey.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")
                    || !unique.add(materialKey)
                    || (previous != null && previous.compareTo(materialKey) >= 0)) {
                throw new IllegalArgumentException(
                        "Sell Challenge materials must be unique and canonically ordered.");
            }
            previous = materialKey;
        }
        definitionSha256 = ChallengePhase3Validation.hash(
                definitionSha256,
                "Challenge definition hash");
    }

    @Override
    public byte[] definitionSha256() {
        return definitionSha256.clone();
    }
}
