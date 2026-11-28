package com.shotzok.challenges;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import org.junit.jupiter.api.Test;

class AutomaticCropDropTrackerTest {
    private static final List<String> COLLECTOR_MATERIALS = List.of(
            "CARROT",
            "WHEAT",
            "SUGAR_CANE",
            "BAMBOO",
            "SEA_PICKLE",
            "SWEET_BERRIES",
            "COBBLESTONE",
            "BASALT",
            "STONE",
            "DIRT",
            "NETHERRACK");

    @Test
    void claimsOneNearbyMatchingDropOnlyOnce() {
        AutomaticCropDropTracker tracker = new AutomaticCropDropTracker();
        tracker.arm("world", 10, 64, 10, "BAMBOO", "farming_bamboo", 2_000L);

        assertEquals("farming_bamboo", tracker.claim("world", 11, 64, 10, "BAMBOO", 1_000L));
        assertNull(tracker.claim("world", 10, 64, 10, "BAMBOO", 1_000L));
    }

    @Test
    void wrongOrExpiredDropsDoNotClaimIdentity() {
        AutomaticCropDropTracker tracker = new AutomaticCropDropTracker();
        tracker.arm("world", 10, 64, 10, "CARROT", "farming_carrots", 2_000L);

        assertNull(tracker.claim("world", 10, 64, 10, "WHEAT", 1_000L));
        assertNull(tracker.claim("world", 10, 64, 10, "CARROT", 2_001L));
        assertEquals(0, tracker.size());
    }

    @Test
    void supportsFreshAutomaticMiningDrops() {
        AutomaticCropDropTracker tracker = new AutomaticCropDropTracker();
        tracker.arm("world", 10, 64, 10, "COBBLESTONE", "mining_cobblestone", 2_000L);

        assertEquals("mining_cobblestone", tracker.claim("world", 10, 64, 10, "COBBLESTONE", 1_000L));
        assertNull(tracker.claim("world", 10, 64, 10, "COBBLESTONE", 1_000L));
    }

    @Test
    void exactNonceTaggedDropDiscardsItsEarlierLocationMarker() {
        AutomaticCropDropTracker tracker = new AutomaticCropDropTracker();
        tracker.arm("world", 10, 64, 10, "SEA_PICKLE", "farming_sea-pickles", 2_000L);

        org.junit.jupiter.api.Assertions.assertTrue(
                tracker.discardExact("world", 10, 64, 10, "SEA_PICKLE"));

        assertEquals(0, tracker.size());
        assertNull(tracker.claim("world", 11, 64, 10, "SEA_PICKLE", 1_000L));
    }

    @Test
    void matchesEveryConfiguredCollectorMaterial() {
        for (String material : COLLECTOR_MATERIALS) {
            AutomaticCropDropTracker tracker = new AutomaticCropDropTracker();
            String challengeId = "challenge_" + material.toLowerCase();
            tracker.arm("world", 10, 64, 10, material, challengeId, 2_000L);

            assertEquals(challengeId, tracker.claim("world", 10, 64, 10, material, 1_000L), material);
        }
    }
}
