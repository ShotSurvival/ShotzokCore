package com.shotzok.analytics;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Ping sampling, the schema-3 migration, aggregation, presentation values and the ping alert. */
@Timeout(30)
class AnalyticsPingTest {
    static final Instant CREATED = Instant.parse("2026-08-01T00:00:00Z");
    static final Instant NOW = Instant.parse("2026-09-25T12:00:00Z");
    @TempDir Path root;
    private AnalyticsStore store;

    @AfterEach void close() { if (store != null) store.close(Duration.ofSeconds(5)); }

    private void open() throws Exception {
        store = new AnalyticsStore(root.resolve("analytics.db"), Clock.fixed(CREATED, ZoneOffset.UTC), Logger.getAnonymousLogger(), 256);
        store.start().get(10, TimeUnit.SECONDS);
    }

    /** Last 12 hours against the same 12 hours one week earlier (UTC, exact windows). */
    private static AnalyticsPeriod window() {
        var end = NOW.atZone(ZoneOffset.UTC);
        return new AnalyticsPeriod(AnalyticsPeriod.Kind.TODAY, "alerts", end.minusHours(12), end,
                end.minusHours(12).minusWeeks(1), end.minusWeeks(1), true);
    }
    private AnalyticsInsights read(boolean excludeStaff) throws Exception {
        return store.insights(window(), NOW, 90, excludeStaff).get(10, TimeUnit.SECONDS);
    }
    private static long at(String instant) { return Instant.parse(instant).toEpochMilli(); }

    // ------------------------------------------------------------ per-minute sample

    @Test void p95IsNearestRankAndInvalidPingsAreIgnoredNotZero() {
        var hundred = PingSample.of(IntStream.rangeClosed(1, 100).toArray(), 90);
        assertEquals(100, hundred.players()); assertEquals(95, hundred.p95Ms()); assertEquals(100, hundred.maxMs());
        assertEquals(50.5, hundred.meanMs(), 1e-9); assertEquals(11, hundred.highPlayers()); assertTrue(hundred.high());

        // 20 values: rank ceil(0.95 * 20) = 19 -> the 19th smallest.
        var twenty = PingSample.of(IntStream.rangeClosed(1, 20).map(i -> i * 10).toArray(), 250);
        assertEquals(190, twenty.p95Ms()); assertEquals(0, twenty.highPlayers()); assertFalse(twenty.high());
        // 3 values: rank ceil(2.85) = 3 -> the maximum; one spike dominates a small population.
        assertEquals(2000, PingSample.of(new int[] {40, 60, 2000}, 250).p95Ms());

        var mixed = PingSample.of(new int[] {0, -1, 60_001, Integer.MAX_VALUE, 80, 120}, 100);
        assertEquals(2, mixed.players(), "0, negative and absurd values are not measurements");
        assertEquals(100.0, mixed.meanMs(), 1e-9); assertEquals(120, mixed.p95Ms()); assertEquals(1, mixed.highPlayers());

        var none = PingSample.of(new int[] {0, 0}, 250);
        assertEquals(0, none.players()); assertTrue(Double.isNaN(none.meanMs())); assertFalse(none.high());
        assertEquals(0, PingSample.of(new int[0], 250).players());
    }

    // ------------------------------------------------------------ migration

    @Test void schemaTwoUpgradesToThreeAndOlderSamplesReadAsUnknownNotZero() throws Exception {
        Path database = root.resolve("analytics.db");
        long old = at("2026-09-18T06:00:00Z");
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + database); var statement = db.createStatement()) {
            for (var migration : AnalyticsSchema.migrations().subList(0, 2)) for (String sql : migration) statement.execute(sql);
            statement.execute("PRAGMA application_id=" + AnalyticsSchema.APPLICATION_ID); statement.execute("PRAGMA user_version=2");
            statement.execute("INSERT INTO analytics_samples VALUES (" + old + ", 5, 1, 0, 1, 5, 12.5, 0, 2, 0, 0)");
        }
        store = new AnalyticsStore(database, Clock.fixed(CREATED, ZoneOffset.UTC), Logger.getAnonymousLogger(), 64);
        var result = store.start().get(10, TimeUnit.SECONDS);
        assertEquals(3, result.schemaVersion()); assertNotNull(result.backup()); assertTrue(Files.isRegularFile(result.backup()));
        store.sample(at("2026-09-25T06:00:00Z"), 2, 0, 0, 0, 2, 10, false, 0, 0, false, PingSample.of(new int[] {100, 300}, 250), 0);

        var facts = read(false);
        assertEquals(1, facts.population().samples(), "the current window has one sample");
        assertEquals(1, facts.ping().tracked()); assertEquals(200.0, facts.ping().meanMs(), 1e-9);
        var previous = facts.previousPing();
        assertEquals(0, previous.tracked(), "a pre-migration minute is not a ping measurement");
        assertTrue(Double.isNaN(previous.meanMs()) && Double.isNaN(previous.meanP95Ms()) && !previous.measured());
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + database);
             var row = db.createStatement().executeQuery("SELECT ping_players, ping_mean, ping_exits FROM analytics_samples WHERE sampled_ms = " + old)) {
            assertTrue(row.next()); row.getInt(1); assertTrue(row.wasNull()); row.getDouble(2); assertTrue(row.wasNull());
            row.getInt(3); assertTrue(row.wasNull());
        }
        var values = AnalyticsDashboardFormat.values(report(facts), AnalyticsSettingsTest.shipped());
        assertEquals("n/a", values.get("ping_percentile_previous")); assertEquals("n/a", values.get("ping_percentile_change"));
        assertEquals("300.0 ms", values.get("ping_percentile"));
    }

    @Test void theSchemaRejectsImpossiblePingRows() throws Exception {
        open(); store.close(Duration.ofSeconds(5)); store = null;
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + root.resolve("analytics.db")); var statement = db.createStatement()) {
            assertThrows(java.sql.SQLException.class, () -> statement.execute(
                    "INSERT INTO analytics_samples(sampled_ms, active, idle, staff, fresh, returning_players, mspt, lag, exits, lag_exits,"
                            + " staff_excluded, ping_players) VALUES (1, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0, -1)"));
            assertThrows(java.sql.SQLException.class, () -> statement.execute(
                    "INSERT INTO analytics_samples(sampled_ms, active, idle, staff, fresh, returning_players, mspt, lag, exits, lag_exits,"
                            + " staff_excluded, ping_players, ping_p95) VALUES (2, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0)"));
        }
    }

    // ------------------------------------------------------------ aggregation

    @Test void aggregationWeightsPlayerMinutesKeepsEmptyMinutesUnmeasuredAndReadsThePreviousPeriod() throws Exception {
        open();
        store.sample(at("2026-09-25T01:00:00Z"), 4, 0, 0, 0, 4, 10, false, 3, 0, false,
                PingSample.of(new int[] {100, 100, 100, 500}, 250), 2);            // mean 200, p95 500, high
        store.sample(at("2026-09-25T02:00:00Z"), 1, 0, 0, 0, 1, 10, false, 1, 0, false,
                PingSample.of(new int[] {50}, 250), 0);                            // mean 50, p95 50
        store.sample(at("2026-09-25T03:00:00Z"), 0, 0, 0, 0, 0, 10, false, 1, 0, false,
                PingSample.of(new int[0], 250), 0);                                // tracked, nobody measured
        store.sample(at("2026-09-25T04:00:00Z"), 1, 0, 0, 0, 1, 10, false, 5, 0, false);   // unknown ping
        store.sample(at("2026-09-25T05:00:00Z"), 9, 0, 0, 0, 9, 10, false, 0, 0, true,
                PingSample.of(new int[] {900}, 250), 0);                           // other staff policy
        store.sample(at("2026-09-18T01:00:00Z"), 2, 0, 0, 0, 2, 10, false, 0, 0, false,
                PingSample.of(new int[] {40, 60}, 250), 0);

        var ping = read(false).ping();
        assertEquals(3, ping.tracked()); assertEquals(2, ping.sampled());
        assertEquals((4 * 200 + 50) / 5.0, ping.meanMs(), 1e-9, "every player-minute weighs the same");
        assertEquals(275.0, ping.meanP95Ms(), 1e-9); assertEquals(500.0, ping.maxP95Ms(), 1e-9);
        assertEquals(1, ping.highMinutes());
        assertEquals(5, ping.exits(), "exits of the ping-unknown minute are left out"); assertEquals(2, ping.exitsNearPing());
        var previous = read(false).previousPing();
        assertEquals(1, previous.sampled()); assertEquals(60.0, previous.meanP95Ms(), 1e-9); assertEquals(0, previous.highMinutes());
        assertEquals(900.0, read(true).ping().meanP95Ms(), 1e-9, "staff-excluded samples are a separate series");

        var values = AnalyticsDashboardFormat.values(report(read(false)), AnalyticsSettingsTest.shipped());
        assertEquals("170.0 ms", values.get("ping_mean")); assertEquals("275.0 ms", values.get("ping_percentile"));
        assertEquals("500.0 ms", values.get("ping_percentile_max")); assertEquals("60.0 ms", values.get("ping_percentile_previous"));
        assertEquals("+215.0 ms", values.get("ping_percentile_change")); assertEquals("1", values.get("ping_high_minutes"));
        assertEquals("2", values.get("ping_samples")); assertEquals("2", values.get("ping_exits"));
        assertEquals("5", values.get("ping_exit_total")); assertEquals("250", values.get("ping_threshold"));
    }

    @Test void aReportWithoutPingHistoryShowsNotAvailable() throws Exception {
        var values = AnalyticsDashboardFormat.values(AnalyticsTestReports.report(true), AnalyticsSettingsTest.shipped());
        for (String key : List.of("ping_mean", "ping_percentile", "ping_percentile_max", "ping_high_minutes", "ping_samples", "ping_exits", "ping_percentile_change"))
            assertEquals("n/a", values.get(key), key);
        var unknown = AnalyticsDashboardFormat.values(report(facts(AnalyticsInsights.Ping.UNKNOWN, AnalyticsInsights.Ping.UNKNOWN, 0)),
                AnalyticsSettingsTest.shipped());
        assertEquals("n/a", unknown.get("ping_percentile")); assertEquals("n/a", unknown.get("ping_samples"));
    }

    // ------------------------------------------------------------ alert

    @Test void pingAlertNeedsAHighP95AnIncreaseAndEnoughMeasuredMinutesOnBothSides() throws Exception {
        var settings = AnalyticsSettingsTest.shipped();
        assertEquals(200, settings.dashboard().alerts().pingP95Ms()); assertEquals(75, settings.dashboard().alerts().pingIncreaseMs());
        var on = signal(settings, ping(1440, 320), ping(1440, 120));
        assertTrue(on.active()); assertEquals("320.0", on.values().get("current")); assertEquals("200.0", on.values().get("increase"));
        assertFalse(signal(settings, ping(1440, 320), ping(1440, 260)).active(), "high but only +60 ms");
        assertFalse(signal(settings, ping(1440, 190), ping(1440, 40)).active(), "a big rise that stays below 200 ms");
        assertNull(signal(settings, ping(1440, 400), AnalyticsInsights.Ping.UNKNOWN), "unknown history is neither alert nor recovery");
        assertNull(signal(settings, AnalyticsInsights.Ping.UNKNOWN, ping(1440, 40)));
        assertNull(signal(settings, ping(10, 400), ping(1440, 40)), "fewer than minimum-samples measured minutes");
        assertNull(signal(settings, new AnalyticsInsights.Ping(1440, 0, Double.NaN, Double.NaN, Double.NaN, 0, 3, 0), ping(1440, 40)),
                "tracked minutes with nobody online are not measurements");
    }

    // ------------------------------------------------------------ settings

    @Test void pingSettingsHaveCodeDefaultsAndAreValidatedLikeTheRest() throws Exception {
        var shipped = AnalyticsSettingsTest.shipped().dashboard();
        assertEquals(250, shipped.highPingMs());
        var yaml = AnalyticsSettingsTest.shippedYaml();
        yaml.set("dashboard.high-ping-ms", 300); yaml.set("dashboard.alerts.ping-p95-ms", 180); yaml.set("dashboard.alerts.ping-increase-ms", 50);
        var owner = AnalyticsSettings.decode(yaml).dashboard();
        assertEquals(300, owner.highPingMs()); assertEquals(180, owner.alerts().pingP95Ms()); assertEquals(50, owner.alerts().pingIncreaseMs());
        for (var edit : List.of(Map.entry("dashboard.high-ping-ms", (Object) "fast"), Map.entry("dashboard.high-ping-ms", (Object) 5),
                Map.entry("dashboard.alerts.ping-p95-ms", (Object) 0), Map.entry("dashboard.alerts.ping-increase-ms", (Object) 1.5),
                Map.entry("dashboard.texts.ping-field-value", (Object) "x".repeat(1025)))) {
            var bad = AnalyticsSettingsTest.shippedYaml(); bad.set(edit.getKey(), edit.getValue());
            assertThrows(IOException.class, () -> AnalyticsSettings.decode(bad), edit.getKey());
        }
    }

    @Test void thePingFieldFollowsTheMsptFieldUnlessTheOwnerPlacedOrRemovedIt() throws Exception {
        var health = AnalyticsSettingsTest.shipped().dashboard().pages().get("health").fields();
        assertEquals(3, health.size());
        assertTrue(health.get(0).value().contains("%mspt%"));
        assertEquals("Network latency (ping)", health.get(1).name()); assertTrue(health.get(1).value().contains("%ping_percentile%"));
        assertFalse(AnalyticsSettingsTest.shipped().dashboard().pages().get("economy").fields().stream()
                .anyMatch(f -> f.value().contains("%ping_")), "only a page with MSPT figures gets ping");

        var own = AnalyticsSettingsTest.shippedYaml();
        own.set("dashboard.pages.health.fields", List.of(Map.of("name", "Lag", "value", "%mspt% / %ping_percentile%")));
        assertEquals(1, AnalyticsSettings.decode(own).dashboard().pages().get("health").fields().size());
        var off = AnalyticsSettingsTest.shippedYaml(); off.set("dashboard.texts.ping-field-name", "");
        assertEquals(2, AnalyticsSettings.decode(off).dashboard().pages().get("health").fields().size());
        var full = AnalyticsSettingsTest.shippedYaml();
        full.set("dashboard.pages.health.fields", IntStream.range(0, 8).mapToObj(i -> Map.of("name", "F" + i, "value", "%mspt%")).toList());
        assertEquals(8, AnalyticsSettings.decode(full).dashboard().pages().get("health").fields().size(), "no free content slot");
    }

    // ------------------------------------------------------------ helpers

    static AnalyticsInsights.Ping ping(long minutes, double p95) {
        return new AnalyticsInsights.Ping(minutes, minutes, p95 / 2, p95, p95 * 2, 0, 0, 0);
    }

    private static AnalyticsAlerts.Signal signal(AnalyticsSettings settings, AnalyticsInsights.Ping now, AnalyticsInsights.Ping before) {
        var facts = facts(now, before, 1440);
        var period = new AnalyticsPeriod(AnalyticsPeriod.Kind.TODAY, "alerts", NOW.minusSeconds(86400).atZone(ZoneOffset.UTC), NOW.atZone(ZoneOffset.UTC),
                NOW.minusSeconds(8 * 86400).atZone(ZoneOffset.UTC), NOW.minusSeconds(7 * 86400).atZone(ZoneOffset.UTC), true);
        var sessions = new AnalyticsReport.Sessions(0, 0, 0, List.of(), 0, 0, 0);
        var r = new AnalyticsReport(period, NOW, AnalyticsReport.Players.EMPTY, AnalyticsReport.Players.EMPTY,
                AnalyticsReport.Online.EMPTY, AnalyticsReport.Online.EMPTY, sessions, sessions,
                List.of(), null, null, null, null, List.of(), List.of(), null, facts);
        return AnalyticsAlerts.evaluate(r, settings).stream().filter(s -> s.key().equals("ping")).findFirst().orElse(null);
    }

    static AnalyticsInsights facts(AnalyticsInsights.Ping now, AnalyticsInsights.Ping before, long samples) {
        Instant since = NOW.minusSeconds(900_000);
        return new AnalyticsInsights(since, since, 0, new AnalyticsInsights.Population(samples, 0, 0, 0, 0, 0, 10, 0, 0, 0),
                List.of(), List.of(), List.of(), List.of(), null, null, now, before);
    }

    private static AnalyticsReport report(AnalyticsInsights facts) {
        var base = AnalyticsTestReports.report(false);
        return new AnalyticsReport(base.period(), base.generatedAt(), base.players(), base.previousPlayers(), base.online(),
                base.previousOnline(), base.sessions(), base.previousSessions(), base.chart(), null, null, null, null,
                List.of(), base.features(), null, facts);
    }
}
