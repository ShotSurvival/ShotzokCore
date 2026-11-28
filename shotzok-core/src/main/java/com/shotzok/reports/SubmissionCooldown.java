package com.shotzok.reports;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Per-player in-memory cooldown shared by report submissions and update reviews. */
public final class SubmissionCooldown {
    private final Map<UUID, Long> untilByPlayer = new HashMap<>();

    public long remainingSeconds(UUID player, long nowMillis) {
        long until = untilByPlayer.getOrDefault(player, 0L);
        if (until <= nowMillis) {
            untilByPlayer.remove(player);
            return 0L;
        }
        return Math.max(1L, (until - nowMillis + 999L) / 1_000L);
    }

    public void start(UUID player, long nowMillis, int seconds) {
        untilByPlayer.put(player, nowMillis + Math.max(0, seconds) * 1_000L);
    }

    public void clear() {
        untilByPlayer.clear();
    }
}
