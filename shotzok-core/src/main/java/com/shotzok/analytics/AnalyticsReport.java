package com.shotzok.analytics;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Every number of one analytics report: the period and, for deltas, the same
 * numbers for the previous equal period. Built by {@link AnalyticsReportBuilder}
 * and rendered by the in-game summary and the Discord embed.
 *
 * <p>{@code economy} and {@code previousEconomy} are null when Money could
 * not be read; {@code supplyNow} and {@code supplyChange} are null when that
 * value is unknown; {@code reviews} is null when there is nothing to show.
 */
public record AnalyticsReport(
        AnalyticsPeriod period,
        Instant generatedAt,
        Players players,
        Players previousPlayers,
        Online online,
        Online previousOnline,
        Sessions sessions,
        Sessions previousSessions,
        List<HourPoint> chart,
        Economy economy,
        Economy previousEconomy,
        Long supplyNow,
        Long supplyChange,
        List<Seller> topSellers,
        List<FeatureUse> features,
        Reviews reviews,
        AnalyticsInsights insights
) {
    public AnalyticsReport {
        Objects.requireNonNull(period, "period");
        Objects.requireNonNull(generatedAt, "generatedAt");
        Objects.requireNonNull(players, "players");
        Objects.requireNonNull(previousPlayers, "previousPlayers");
        Objects.requireNonNull(online, "online");
        Objects.requireNonNull(previousOnline, "previousOnline");
        Objects.requireNonNull(sessions, "sessions");
        Objects.requireNonNull(previousSessions, "previousSessions");
        chart = List.copyOf(chart);
        topSellers = List.copyOf(topSellers);
        features = List.copyOf(features);
    }

    /** Compatibility for callers building the legacy summary only. */
    public AnalyticsReport(AnalyticsPeriod period, Instant generatedAt, Players players, Players previousPlayers,
            Online online, Online previousOnline, Sessions sessions, Sessions previousSessions,
            List<HourPoint> chart, Economy economy, Economy previousEconomy, Long supplyNow, Long supplyChange,
            List<Seller> topSellers, List<FeatureUse> features, Reviews reviews) {
        this(period, generatedAt, players, previousPlayers, online, previousOnline, sessions, previousSessions,
                chart, economy, previousEconomy, supplyNow, supplyChange, topSellers, features, reviews, null);
    }

    public record Players(int unique, int newPlayers, int sessions, long playtimeMillis,
                          Retention dayOne, Retention daySeven) {
        public static final Players EMPTY = new Players(0, 0, 0, 0L, Retention.EMPTY, Retention.EMPTY);

        public long averagePlaytimeMillis() {
            return unique == 0 ? 0L : playtimeMillis / unique;
        }
    }

    /** {@code returned} of {@code cohort} new players came back on day N. */
    public record Retention(int cohort, int returned) {
        public static final Retention EMPTY = new Retention(0, 0);
    }

    /** Online counts from the minute samples. {@code average} is NaN without samples. */
    public record Online(int peak, Instant peakHour, double average, long samples) {
        public static final Online EMPTY = new Online(0, null, Double.NaN, 0L);
    }

    /** Average online players in one hour, or null when that hour has no samples. */
    public record HourPoint(Instant hourStart, Double average) {
    }

    /**
     * Ended sessions that started in the period. {@code averageMillis} and
     * {@code medianMillis} are -1 without sessions; {@code buckets} follows the
     * configured edges; {@code newSessions} are new players' first sessions.
     */
    public record Sessions(int count, long averageMillis, long medianMillis, List<Integer> buckets,
                           int bounces, int newSessions, int newBounces) {
        public Sessions {
            buckets = List.copyOf(buckets);
        }
    }

    public record Economy(long sellCents, long auctionCents, long auctionSales,
                          long bankTaxCents, long payTaxCents, long transferCents,
                          long transferCount) {
    }

    public record Seller(UUID playerId, String name, long cents) {
    }

    public record FeatureUse(String feature, long uses, long previousUses) {
    }

    /**
     * Reviews of one update-book edition: {@code distribution.get(0)} is the
     * number of one-star ratings; {@code average} is NaN without ratings.
     */
    public record Reviews(String edition, int count, int rated, double average,
                          List<Integer> distribution, int inPeriod) {
        public Reviews {
            distribution = List.copyOf(distribution);
        }
    }
}
