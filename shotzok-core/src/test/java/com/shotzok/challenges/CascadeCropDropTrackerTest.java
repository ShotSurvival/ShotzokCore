package com.shotzok.challenges;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class CascadeCropDropTrackerTest {
    @Test
    void eachUpperSegmentCanArmExactlyOneMatchingDrop() {
        CascadeCropDropTracker tracker = new CascadeCropDropTracker();
        ChallengeDropPolicy.Identity identity = identity("sugar-cane");
        tracker.arm("world", 4, 65, 8, "SUGAR_CANE", identity, 2_000L);
        tracker.arm("world", 4, 66, 8, "SUGAR_CANE", identity, 2_000L);

        assertEquals(identity, tracker.claim("world", 4, 65, 8, "SUGAR_CANE", 1, 1_000L));
        assertEquals(identity, tracker.claim("world", 4, 66, 8, "SUGAR_CANE", 1, 1_000L));
        assertNull(tracker.claim("world", 4, 66, 8, "SUGAR_CANE", 1, 1_000L));
    }

    @Test
    void wrongMaterialLocationOrStackCannotStealTheMarker() {
        CascadeCropDropTracker tracker = new CascadeCropDropTracker();
        ChallengeDropPolicy.Identity identity = identity("bamboo");
        tracker.arm("world", 4, 70, 8, "BAMBOO", identity, 2_000L);

        assertNull(tracker.claim("world", 5, 70, 8, "BAMBOO", 1, 1_000L));
        assertNull(tracker.claim("world", 4, 70, 8, "SUGAR_CANE", 1, 1_000L));
        assertNull(tracker.claim("world", 4, 70, 8, "BAMBOO", 32, 1_000L));
        assertEquals(identity, tracker.claim("world", 4, 70, 8, "BAMBOO", 1, 1_000L));
    }

    @Test
    void expiredMarkerNeverTagsLaterItems() {
        CascadeCropDropTracker tracker = new CascadeCropDropTracker();
        tracker.arm("world", 4, 70, 8, "BAMBOO", identity("bamboo"), 2_000L);

        assertNull(tracker.claim("world", 4, 70, 8, "BAMBOO", 1, 2_001L));
        assertEquals(0, tracker.size());
    }

    private ChallengeDropPolicy.Identity identity(String challenge) {
        return new ChallengeDropPolicy.Identity("2026-07-16", challenge, UUID.randomUUID());
    }
}
