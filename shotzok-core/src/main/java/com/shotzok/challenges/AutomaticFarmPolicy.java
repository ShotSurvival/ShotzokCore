package com.shotzok.challenges;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

final class AutomaticFarmPolicy {
    private AutomaticFarmPolicy() {
    }

    static AutomaticFarmIdentity verified(AutomaticFarmIdentity entity, AutomaticFarmIdentity stack) {
        return entity != null && entity.equals(stack) ? entity : null;
    }

    static boolean canCredit(
            AutomaticFarmIdentity identity,
            String currentBatch,
            String activeChallengeId,
            long nowMillis,
            long maximumAgeMillis
    ) {
        if (identity == null
                || !identity.batch().equals(currentBatch)
                || !identity.challengeId().equals(activeChallengeId)
                || identity.createdAtMillis() > nowMillis) {
            return false;
        }
        return maximumAgeMillis <= 0L || nowMillis - identity.createdAtMillis() <= maximumAgeMillis;
    }

    static int creditAmount(int stackAmount, int maximumProductionAmount) {
        return Math.max(0, Math.min(stackAmount, Math.max(1, maximumProductionAmount)));
    }

    static Map<UUID, Integer> sharedCredits(Set<UUID> owners, Set<UUID> eligibleOwners, int amount) {
        return sharedCredits(owners, eligibleOwners, amount, null);
    }

    static Map<UUID, Integer> sharedCredits(
            Set<UUID> owners,
            Set<UUID> eligibleOwners,
            int amount,
            UUID alreadyCreditedOwner
    ) {
        if (amount <= 0 || owners.isEmpty() || eligibleOwners.isEmpty()) {
            return Map.of();
        }
        Map<UUID, Integer> credits = new HashMap<>();
        for (UUID owner : owners) {
            if (eligibleOwners.contains(owner) && !owner.equals(alreadyCreditedOwner)) {
                credits.put(owner, amount);
            }
        }
        return Map.copyOf(credits);
    }
}
