package com.shotzok.analytics;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Session-length statistics of one period: average, median, the configured
 * length buckets and the bounce rate, overall and for new players' first
 * session. Only ended sessions are passed in; a player still online counts
 * once they quit, and a session closed after a crash ends at the heartbeat.
 */
public final class SessionLengths {
    private SessionLengths() {
    }

    /** One ended session: its length and whether it was a new player's first-ever session. */
    public record Sample(long millis, boolean firstOfNewPlayer) {
    }

    public static AnalyticsReport.Sessions summarize(List<Sample> samples, AnalyticsSettings.SessionRules rules) {
        List<Duration> edges = rules.edges();
        List<Integer> buckets = new ArrayList<>(Collections.nCopies(edges.size() + 1, 0));
        long bounceMillis = rules.bounce().toMillis();
        List<Long> lengths = new ArrayList<>(samples.size());
        long total = 0L;
        int bounces = 0;
        int newSessions = 0;
        int newBounces = 0;
        for (Sample sample : samples) {
            long length = Math.max(0L, sample.millis());
            lengths.add(length);
            total += length;
            int bucket = 0;
            while (bucket < edges.size() && length >= edges.get(bucket).toMillis()) {
                bucket++;
            }
            buckets.set(bucket, buckets.get(bucket) + 1);
            boolean bounce = length < bounceMillis;
            if (bounce) {
                bounces++;
            }
            if (sample.firstOfNewPlayer()) {
                newSessions++;
                if (bounce) {
                    newBounces++;
                }
            }
        }
        if (lengths.isEmpty()) {
            return new AnalyticsReport.Sessions(0, -1L, -1L, buckets, 0, 0, 0);
        }
        Collections.sort(lengths);
        int middle = lengths.size() / 2;
        long median = lengths.size() % 2 == 1
                ? lengths.get(middle)
                : (lengths.get(middle - 1) + lengths.get(middle)) / 2L;
        return new AnalyticsReport.Sessions(lengths.size(), total / lengths.size(), median, buckets,
                bounces, newSessions, newBounces);
    }
}
