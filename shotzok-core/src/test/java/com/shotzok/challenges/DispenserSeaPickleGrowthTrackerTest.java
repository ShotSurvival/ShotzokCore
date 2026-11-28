package com.shotzok.challenges;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class DispenserSeaPickleGrowthTrackerTest {
    @Test
    void releasesPlacedMarkerAfterDispenserGrowth() {
        DispenserSeaPickleGrowthTracker tracker = new DispenserSeaPickleGrowthTracker();
        tracker.arm("world", 10, 64, 10, 1, 2_000L);

        assertTrue(tracker.claimGrowth("world", 10, 64, 10, 4, 1_000L));
        assertFalse(tracker.claimGrowth("world", 10, 64, 10, 4, 1_000L));
    }

    @Test
    void doesNotReleaseMarkerWhenBoneMealDidNotGrowPickles() {
        DispenserSeaPickleGrowthTracker tracker = new DispenserSeaPickleGrowthTracker();
        tracker.arm("world", 10, 64, 10, 1, 2_000L);

        assertFalse(tracker.claimGrowth("world", 10, 64, 10, 1, 1_000L));
        assertTrue(tracker.claimGrowth("world", 10, 64, 10, 4, 1_500L));
    }

    @Test
    void expiresAndRearmsAtTheLatestObservedAmount() {
        DispenserSeaPickleGrowthTracker tracker = new DispenserSeaPickleGrowthTracker();
        tracker.arm("world", 10, 64, 10, 1, 1_000L);

        assertFalse(tracker.claimGrowth("world", 10, 64, 10, 4, 1_001L));
        assertEquals(0, tracker.size());

        tracker.arm("world", 10, 64, 10, 4, 3_000L);
        assertFalse(tracker.claimGrowth("world", 10, 64, 10, 4, 2_000L));
    }
}
