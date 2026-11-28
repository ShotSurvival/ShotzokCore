package com.shotzok.challenges;

import java.util.UUID;

final class ChallengeDropPolicy {
    private ChallengeDropPolicy() {
    }

    static Identity verified(Identity entity, Identity stack) {
        return entity != null && entity.equals(stack) ? entity : null;
    }

    static boolean canCredit(Identity identity, UUID picker, String currentCycle, String activeChallengeId) {
        return identity != null
                && identity.owner().equals(picker)
                && identity.batch().equals(currentCycle)
                && identity.challengeId().equals(activeChallengeId);
    }

    record Identity(String batch, String challengeId, UUID owner) {
    }
}
