package com.shotzok.analytics;

import com.shotzok.economy.money.MoneyEconomyInsights;
import java.time.Instant;
import java.util.List;

/** Additional report facts; absent history is kept distinct from a measured zero. */
public record AnalyticsInsights(Instant collectingSince, Instant detailsSince, long droppedEvents,
        Population population, List<Action> actions, List<Milestone> milestones, List<Cohort> cohorts,
        List<Marker> markers, MoneyEconomyInsights money, MoneyEconomyInsights previousMoney,
        Ping ping, Ping previousPing) {
    public AnalyticsInsights {
        actions = List.copyOf(actions); milestones = List.copyOf(milestones);
        cohorts = List.copyOf(cohorts); markers = List.copyOf(markers);
        ping = ping == null ? Ping.UNKNOWN : ping; previousPing = previousPing == null ? Ping.UNKNOWN : previousPing;
    }
    /** Facts without ping history: both periods read as unknown. */
    public AnalyticsInsights(Instant collectingSince, Instant detailsSince, long droppedEvents,
            Population population, List<Action> actions, List<Milestone> milestones, List<Cohort> cohorts,
            List<Marker> markers, MoneyEconomyInsights money, MoneyEconomyInsights previousMoney) {
        this(collectingSince, detailsSince, droppedEvents, population, actions, milestones, cohorts, markers,
                money, previousMoney, Ping.UNKNOWN, Ping.UNKNOWN);
    }
    public AnalyticsInsights withMoney(MoneyEconomyInsights current, MoneyEconomyInsights previous) {
        return new AnalyticsInsights(collectingSince, detailsSince, droppedEvents, population,
                actions, milestones, cohorts, markers, current, previous, ping, previousPing);
    }
    /** Player-minutes are sample counts, not an assertion of exact active playtime. */
    public record Population(long samples, long active, long idle, long staff, long fresh, long returning,
                             double meanMspt, long lagSamples, long exits, long exitsNearLag) { }
    /**
     * Network latency from the same minute samples as {@link Population}. {@code tracked} counts
     * minutes sampled since ping collection existed (schema 3); older minutes are unknown, never
     * 0 ms. {@code sampled} counts tracked minutes that had at least one valid ping; the means are
     * NaN without one. {@code meanMs} weights every player-minute equally; {@code meanP95Ms} and
     * {@code maxP95Ms} are over the per-minute nearest-rank p95. A high-ping minute is one whose
     * p95 reached the threshold in force when it was sampled. {@code exits} and
     * {@code exitsNearPing} cover tracked minutes only.
     */
    public record Ping(long tracked, long sampled, double meanMs, double meanP95Ms, double maxP95Ms,
                       long highMinutes, long exits, long exitsNearPing) {
        public static final Ping UNKNOWN = new Ping(0, 0, Double.NaN, Double.NaN, Double.NaN, 0, 0, 0);
        /** At least one minute with a valid ping: the means are measurements. */
        public boolean measured() { return sampled > 0 && Double.isFinite(meanP95Ms); }
    }
    public record Action(String key, long count, int players, int repeatPlayers) { }
    public record Milestone(String key, int reached, int eligible, long medianMillis) { }
    public record Cohort(String week, int players, AnalyticsReport.Retention dayOne,
                         AnalyticsReport.Retention daySeven, AnalyticsReport.Retention dayThirty) { }
    /** Equal elapsed windows before and after a release/event, capped at seven days. */
    public record Marker(String label, Instant at, int beforePlayers, int afterPlayers,
                         long beforeActions, long afterActions, long windowMillis) { }
}
