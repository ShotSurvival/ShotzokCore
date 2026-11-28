package com.shotzok.economy.sell;

import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Suppresses identical feedback emitted by replayed callbacks in the same
 * short transition window. Distinct messages and deliberate later actions are
 * unaffected.
 */
final class SellFeedbackDeduplicator {
    static final long WINDOW_NANOS = Duration.ofMillis(250L).toNanos();
    private static final int MAX_TRACKED_PLAYERS = 4_096;

    private final Map<UUID, LastFeedback> lastByPlayer =
            new ConcurrentHashMap<>();

    boolean shouldDeliver(
            UUID playerId,
            SellMessageDelivery delivery,
            String rendered,
            long nowNanos
    ) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(delivery, "delivery");
        Objects.requireNonNull(rendered, "rendered");
        LastFeedback candidate = new LastFeedback(
                delivery,
                rendered,
                nowNanos);
        LastFeedback previous = lastByPlayer.put(playerId, candidate);
        boolean duplicate = previous != null
                && previous.delivery() == delivery
                && previous.rendered().equals(rendered)
                && nowNanos >= previous.sentAtNanos()
                && nowNanos - previous.sentAtNanos() < WINDOW_NANOS;
        if (duplicate) {
            lastByPlayer.put(playerId, previous);
        }
        if (lastByPlayer.size() > MAX_TRACKED_PLAYERS) {
            long staleBefore = nowNanos - WINDOW_NANOS;
            lastByPlayer.entrySet().removeIf(entry ->
                    entry.getValue().sentAtNanos() < staleBefore);
        }
        return !duplicate;
    }

    void forget(UUID playerId) {
        if (playerId != null) {
            lastByPlayer.remove(playerId);
        }
    }

    private record LastFeedback(
            SellMessageDelivery delivery,
            String rendered,
            long sentAtNanos
    ) {
    }
}
