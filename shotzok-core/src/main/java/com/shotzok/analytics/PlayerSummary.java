package com.shotzok.analytics;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One player's recorded activity for {@code /analytics player}. Sessions and
 * playtime cover only the kept sessions. {@code lastSeen} is null when no
 * ended session is kept; {@code averageMillis} is -1 without an ended session.
 * {@code onlineNow} is false for a vanished player the viewer may not see, and
 * that player's current session is then left out of every number.
 */
public record PlayerSummary(
        UUID player,
        String name,
        Instant firstSeen,
        Instant lastSeen,
        boolean onlineNow,
        int sessions,
        long playtimeMillis,
        long averageMillis,
        long longestMillis,
        int recentSessions
) {
    public PlayerSummary {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(firstSeen, "firstSeen");
    }

    /**
     * Applies the vanish decision: {@code visible} means the player is online
     * and the viewer may see that, so the current session counts up to now.
     */
    static PlayerSummary of(AnalyticsStore.PlayerStats stats, boolean visible, long nowMs) {
        int sessions = stats.closedSessions();
        long playtime = stats.closedPlaytimeMs();
        int recent = stats.recentClosed();
        if (visible && stats.openJoinMs() != null) {
            sessions++;
            playtime += Math.max(0L, nowMs - stats.openJoinMs());
            if (stats.openJoinMs() >= nowMs - 7L * 86_400_000L) {
                recent++;
            }
        }
        // Recovered sessions of unknown length add nothing to playtime and are not averaged in.
        long average = stats.measuredSessions() == 0 ? -1L : stats.closedPlaytimeMs() / stats.measuredSessions();
        return new PlayerSummary(stats.player(), stats.name(), Instant.ofEpochMilli(stats.firstSeenMs()),
                stats.lastQuitMs() == null ? null : Instant.ofEpochMilli(stats.lastQuitMs()), visible,
                sessions, playtime, average, stats.longestMs(), recent);
    }
}
