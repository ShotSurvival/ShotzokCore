package com.shotzok.challenges;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class ChallengeAdminSelectionPolicyTest {
    @Test
    void enablesDisabledDefinitionRegardlessOfMinimum() {
        assertEquals(
                ChallengeAdminSelectionPolicy.Decision.ENABLE,
                ChallengeAdminSelectionPolicy.decide(false, 1, 3));
    }

    @Test
    void disablesWhenEnoughDefinitionsRemain() {
        assertEquals(
                ChallengeAdminSelectionPolicy.Decision.DISABLE,
                ChallengeAdminSelectionPolicy.decide(true, 4, 3));
    }

    @Test
    void blocksDisablingAtConfiguredMinimum() {
        assertEquals(
                ChallengeAdminSelectionPolicy.Decision.BLOCK_MINIMUM,
                ChallengeAdminSelectionPolicy.decide(true, 3, 3));
    }

    @Test
    void activeChallengeCanAlwaysBeDeactivated() {
        assertEquals(
                ChallengeAdminSelectionPolicy.ActiveDecision.DEACTIVATE,
                ChallengeAdminSelectionPolicy.decideActive(true, 3, 3));
    }

    @Test
    void inactiveChallengeRequiresFreeCategorySlot() {
        assertEquals(
                ChallengeAdminSelectionPolicy.ActiveDecision.ACTIVATE,
                ChallengeAdminSelectionPolicy.decideActive(false, 2, 3));
        assertEquals(
                ChallengeAdminSelectionPolicy.ActiveDecision.BLOCK_MAXIMUM,
                ChallengeAdminSelectionPolicy.decideActive(false, 3, 3));
    }
}
