package com.shotzok.challenges;

final class ChallengeAdminSelectionPolicy {
    enum Decision {
        ENABLE,
        DISABLE,
        BLOCK_MINIMUM
    }

    enum ActiveDecision {
        ACTIVATE,
        DEACTIVATE,
        BLOCK_MAXIMUM
    }

    private ChallengeAdminSelectionPolicy() {
    }

    static Decision decide(boolean currentlyEnabled, int enabledCount, int requiredCount) {
        if (!currentlyEnabled) {
            return Decision.ENABLE;
        }
        return enabledCount > Math.max(0, requiredCount)
                ? Decision.DISABLE
                : Decision.BLOCK_MINIMUM;
    }

    static ActiveDecision decideActive(boolean currentlyActive, int activeCount, int maximumCount) {
        if (currentlyActive) {
            return ActiveDecision.DEACTIVATE;
        }
        return activeCount < Math.max(0, maximumCount)
                ? ActiveDecision.ACTIVATE
                : ActiveDecision.BLOCK_MAXIMUM;
    }
}
