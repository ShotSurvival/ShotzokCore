package com.shotzok.analytics;

import static com.shotzok.analytics.AnalyticsStoreTest.ZONE;
import static com.shotzok.analytics.AnalyticsStoreTest.local;

import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.bukkit.configuration.file.YamlConfiguration;

/** Shared fixtures for analytics tests in other packages (the Discord embed). */
public final class AnalyticsTestReports {
    private AnalyticsTestReports() {
    }

    public static AnalyticsSettings shippedSettings() throws Exception {
        return AnalyticsSettingsTest.shipped();
    }

    public static YamlConfiguration shippedYaml() throws Exception {
        com.shotzok.economy.sell.PaperRegistryTestBootstrap.install();
        return AnalyticsSettingsTest.shippedYaml();
    }

    /** The daily report of 24 Sep 2026; {@code economy} false means Money was unavailable. */
    public static AnalyticsReport report(boolean economy) {
        return report(economy, "<red>Seller");
    }

    /** The daily report with detailed facts whose current/previous ping p95 averages are given (NaN = unknown). */
    public static AnalyticsReport reportWithPing(double p95, double previousP95) {
        var base = report(true);
        var facts = new AnalyticsInsights(base.period().start().toInstant().minusSeconds(30 * 86400L),
                base.period().start().toInstant().minusSeconds(30 * 86400L), 0,
                new AnalyticsInsights.Population(1440, 10, 2, 0, 1, 11, 12, 3, 4, 1), List.of(), List.of(), List.of(), List.of(), null, null,
                Double.isNaN(p95) ? AnalyticsInsights.Ping.UNKNOWN : AnalyticsPingTest.ping(1440, p95),
                Double.isNaN(previousP95) ? AnalyticsInsights.Ping.UNKNOWN : AnalyticsPingTest.ping(1440, previousP95));
        return new AnalyticsReport(base.period(), base.generatedAt(), base.players(), base.previousPlayers(), base.online(),
                base.previousOnline(), base.sessions(), base.previousSessions(), base.chart(), base.economy(), base.previousEconomy(),
                base.supplyNow(), base.supplyChange(), base.topSellers(), base.features(), base.reviews(), facts);
    }

    public static AnalyticsReport report(boolean economy, String secondSeller) {
        AnalyticsPeriod period = AnalyticsPeriod.daily(LocalDate.of(2026, 9, 24), ZONE);
        List<AnalyticsReport.HourPoint> chart = new ArrayList<>();
        for (int hour = 0; hour < 24; hour++) {
            chart.add(new AnalyticsReport.HourPoint(local(2026, 9, 24, hour, 0), hour < 6 ? null : (double) hour));
        }
        List<AnalyticsReport.Seller> sellers = new ArrayList<>();
        sellers.add(new AnalyticsReport.Seller(UUID.randomUUID(), "Seller_1", 20_000));
        sellers.add(new AnalyticsReport.Seller(UUID.randomUUID(), secondSeller, 5_000));
        return new AnalyticsReport(period, local(2026, 9, 25, 9, 0),
                new AnalyticsReport.Players(12, 3, 20, Duration.ofHours(30).toMillis(),
                        new AnalyticsReport.Retention(4, 2), AnalyticsReport.Retention.EMPTY),
                new AnalyticsReport.Players(10, 1, 15, Duration.ofHours(20).toMillis(),
                        AnalyticsReport.Retention.EMPTY, AnalyticsReport.Retention.EMPTY),
                new AnalyticsReport.Online(9, local(2026, 9, 24, 21, 0), 4.25, 900),
                new AnalyticsReport.Online(7, local(2026, 9, 23, 20, 0), 3.0, 1000),
                new AnalyticsReport.Sessions(10, 1_800_000L, 600_000L, List.of(2, 3, 1, 2, 1, 1), 3, 4, 2),
                new AnalyticsReport.Sessions(8, 1_200_000L, 900_000L, List.of(1, 1, 1, 3, 1, 1), 1, 2, 0),
                chart,
                economy ? new AnalyticsReport.Economy(25_000, 10_000, 3, 500, 200, 7_000, 4) : null,
                economy ? new AnalyticsReport.Economy(10_000, 10_000, 3, 500, 100, 7_000, 4) : null,
                economy ? 1_000_000L : null,
                economy ? 2_000L : null,
                economy ? sellers : List.of(),
                List.of(new AnalyticsReport.FeatureUse("sell", 30, 20),
                        new AnalyticsReport.FeatureUse("auction", 4, 0)),
                economy ? new AnalyticsReport.Reviews("<red>edition", 3, 2, 4.5,
                        Arrays.asList(0, 0, 0, 1, 1), 1) : null);
    }
}
