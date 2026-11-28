package com.shotzok.homes;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

final class HomeSlotPolicyTest {
    @Test
    void storedHomeRemainsUnlockedAfterRankLimitDrops() {
        assertTrue(HomeSlotPolicy.isUnlocked(5, 3, true));
    }

    @Test
    void deletingStoredHomeLocksFormerRankSlotAgain() {
        assertFalse(HomeSlotPolicy.isUnlocked(5, 3, false));
    }

    @Test
    void currentEntitlementStillUnlocksEmptySlots() {
        assertTrue(HomeSlotPolicy.isUnlocked(3, 3, false));
    }

    @Test
    void invalidSlotNeverUnlocksFromStoredData() {
        assertFalse(HomeSlotPolicy.isUnlocked(0, 3, true));
    }
}
