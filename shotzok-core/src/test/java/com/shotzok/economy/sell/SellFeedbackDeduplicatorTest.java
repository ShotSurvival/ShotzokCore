package com.shotzok.economy.sell;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class SellFeedbackDeduplicatorTest {
    @Test
    void replayedCallbackIsSuppressedButDistinctAndLaterFeedbackIsDelivered() {
        SellFeedbackDeduplicator deduplicator =
                new SellFeedbackDeduplicator();
        UUID playerId = UUID.randomUUID();
        long start = 1_000_000_000L;

        assertTrue(deduplicator.shouldDeliver(
                playerId,
                SellMessageDelivery.ACTION_BAR,
                "Preparing",
                start));
        assertFalse(deduplicator.shouldDeliver(
                playerId,
                SellMessageDelivery.ACTION_BAR,
                "Preparing",
                start + 1L));
        assertTrue(deduplicator.shouldDeliver(
                playerId,
                SellMessageDelivery.ACTION_BAR,
                "Unavailable",
                start + 2L));
        assertTrue(deduplicator.shouldDeliver(
                playerId,
                SellMessageDelivery.CHAT,
                "Unavailable",
                start + 3L));
        assertTrue(deduplicator.shouldDeliver(
                playerId,
                SellMessageDelivery.ACTION_BAR,
                "Preparing",
                start + SellFeedbackDeduplicator.WINDOW_NANOS));
    }
}
