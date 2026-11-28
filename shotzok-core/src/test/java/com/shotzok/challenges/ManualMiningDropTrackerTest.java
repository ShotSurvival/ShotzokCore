package com.shotzok.challenges;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class ManualMiningDropTrackerTest {
    @Test
    void transfersTheChallengeAndBreakerToTheFreshDrop() {
        ManualMiningDropTracker tracker = new ManualMiningDropTracker();
        UUID breaker = UUID.randomUUID();
        tracker.arm(
                "world", 10, 64, 10, "mining_cobblestone",
                "STONE", "COBBLESTONE", breaker, 1_000L, 2_000L);

        ManualMiningDropTracker.Identity identity =
                tracker.claim("world", 10, 64, 10, "STONE", 1_000L);

        assertEquals("mining_cobblestone", identity.challengeId());
        assertEquals("COBBLESTONE", identity.itemMaterial());
        assertEquals(breaker, identity.breaker());
        assertNull(tracker.claim("world", 10, 64, 10, "STONE", 1_000L));
    }

    @Test
    void rejectsWrongLocationsAndExpiredBreaks() {
        ManualMiningDropTracker tracker = new ManualMiningDropTracker();
        tracker.arm(
                "world", 10, 64, 10, "mining_cobblestone",
                "STONE", "COBBLESTONE", UUID.randomUUID(), 1_000L, 2_000L);

        assertNull(tracker.claim("world", 11, 64, 10, "STONE", 1_000L));
        assertNull(tracker.claim("world", 10, 64, 10, "DIRT", 1_000L));
        assertNull(tracker.claim("world", 10, 64, 10, "STONE", 2_001L));
    }

    @Test
    void purgesExpiredEntriesWhenArmingANewDrop() {
        ManualMiningDropTracker tracker = new ManualMiningDropTracker();
        tracker.arm(
                "world", 10, 64, 10, "old",
                "STONE", "COBBLESTONE", UUID.randomUUID(), 1_000L, 1_500L);
        tracker.arm(
                "world", 11, 64, 10, "new",
                "STONE", "COBBLESTONE", UUID.randomUUID(), 2_000L, 3_000L);

        assertNull(tracker.claim("world", 10, 64, 10, "STONE", 2_000L));
    }
}
