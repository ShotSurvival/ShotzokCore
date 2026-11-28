package com.shotzok.analytics;

import java.util.Arrays;

/**
 * One minute's network latency summary for the players an activity sample counts.
 *
 * <p>{@code Player#getPing()} is the server's keep-alive round trip. It can spike during
 * teleports and chunk sending while TPS and MSPT look healthy, which MSPT-based lag cannot
 * see. A value of zero or less (not measured yet, just joined) or above {@link #MAX_VALID_MS}
 * is not a measurement and is ignored rather than averaged in as 0 ms. With no valid ping
 * the minute still records that ping was tracked ({@code players == 0}) but has no values.
 *
 * @param players     players with a valid ping
 * @param meanMs      mean ping, NaN when {@code players == 0}
 * @param p95Ms       nearest-rank 95th percentile, 0 when {@code players == 0}
 * @param maxMs       highest ping, 0 when {@code players == 0}
 * @param highPlayers players at or above {@code highMs}
 * @param highMs      the high-ping threshold in force when the minute was sampled
 */
record PingSample(int players, double meanMs, int p95Ms, int maxMs, int highPlayers, int highMs) {
    /** A minute-long round trip is a stalled connection, not a latency figure. */
    static final int MAX_VALID_MS = 60_000;

    static PingSample of(int[] pings, int highMs) {
        int[] valid = Arrays.stream(pings).filter(ping -> ping > 0 && ping <= MAX_VALID_MS).sorted().toArray();
        int n = valid.length;
        if (n == 0) return new PingSample(0, Double.NaN, 0, 0, 0, highMs);
        long sum = 0;
        int high = 0;
        for (int ping : valid) {
            sum += ping;
            if (ping >= highMs) high++;
        }
        // Nearest rank: the smallest value with at least 95% of the samples at or below it.
        int rank = (95 * n + 99) / 100;
        return new PingSample(n, (double) sum / n, valid[rank - 1], valid[n - 1], high, highMs);
    }

    /** True when this minute counts as a high-ping minute: its p95 reached the threshold. */
    boolean high() {
        return players > 0 && p95Ms >= highMs;
    }
}
