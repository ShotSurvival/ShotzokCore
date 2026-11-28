package com.shotzok.analytics;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(30)
class AnalyticsInsightsTest {
    static final Instant CREATED = Instant.parse("2026-08-01T00:00:00Z");
    static final ZoneId ZONE = ZoneId.of("Europe/Brussels");
    @TempDir Path root;
    private AnalyticsStore store;

    private void open() throws Exception {
        store = new AnalyticsStore(root.resolve("analytics.db"), Clock.fixed(CREATED, ZoneOffset.UTC), Logger.getAnonymousLogger(), 256);
        store.start().get(10, TimeUnit.SECONDS);
    }
    @AfterEach void close() { if (store != null) store.close(Duration.ofSeconds(5)); }
    private static long ms(String date) { return Instant.parse(date).toEpochMilli(); }
    private AnalyticsInsights read(String choice, String now, boolean excludeStaff) throws Exception {
        Instant end = Instant.parse(now);
        return store.insights(AnalyticsPeriod.forChoice(choice, end, ZONE).orElseThrow(), end, 90, excludeStaff).get();
    }

    @Test void actionsAreIdempotentAndMilestonesWaitForAWholeObservationDay() throws Exception {
        open(); UUID a = UUID.randomUUID(), b = UUID.randomUUID(), staff = UUID.randomUUID();
        long join = ms("2026-09-24T08:00:00Z");
        store.sessionOpened(a, "Alpha", join, true);
        store.sessionOpened(b, "Recent", ms("2026-09-25T08:00:00Z"), true);
        store.sessionOpened(staff, "Staff", join, true, true);
        store.action(a, "sell-completed", "receipt-1", join + 60_000, false);
        store.action(a, "sell-completed", "receipt-1", join + 60_000, false);
        store.action(a, "sell-completed", "receipt-2", join + 180_000, false);
        store.action(b, "sell-completed", "recent", ms("2026-09-25T08:01:00Z"), false);
        store.action(staff, "sell-completed", "staff", join + 60_000, true);
        store.action(a, "home-saved", "too-late", join + 86_400_000L, false);
        AnalyticsInsights facts = read("7d", "2026-09-25T12:00:00Z", true);
        var sales = facts.actions().stream().filter(x -> x.key().equals("sell-completed")).findFirst().orElseThrow();
        assertEquals(3, sales.count()); assertEquals(2, sales.players()); assertEquals(1, sales.repeatPlayers());
        var milestone = facts.milestones().stream().filter(x -> x.key().equals("sell-completed")).findFirst().orElseThrow();
        assertEquals(1, milestone.eligible()); assertEquals(1, milestone.reached()); assertEquals(60_000, milestone.medianMillis());
        var home = facts.milestones().stream().filter(x -> x.key().equals("home-saved")).findFirst().orElseThrow();
        assertEquals(0, home.reached(), "the 24-hour end is exclusive"); assertEquals(-1, home.medianMillis());
    }

    @Test void weeklyCohortsRequireARejoinOnACompletedTargetDay() throws Exception {
        open(); UUID returned = UUID.randomUUID(), overnight = UUID.randomUUID(), immature = UUID.randomUUID();
        long join = ms("2026-08-20T10:00:00Z");
        store.sessionOpened(returned, "Returned", join, true); store.sessionClosed(returned, join + 60_000);
        for (String day : List.of("2026-08-21T10:00:00Z", "2026-08-27T10:00:00Z", "2026-09-19T10:00:00Z")) {
            store.sessionOpened(returned, "Returned", ms(day), false); store.sessionClosed(returned, ms(day) + 60_000);
        }
        store.sessionOpened(overnight, "Overnight", join, true); store.sessionClosed(overnight, join + 172_800_000L);
        store.sessionOpened(immature, "Immature", ms("2026-09-24T10:00:00Z"), true);
        store.sessionClosed(immature, ms("2026-09-24T11:00:00Z"));
        store.sessionOpened(immature, "Immature", ms("2026-09-25T10:00:00Z"), false);
        var facts = read("7d", "2026-09-25T12:00:00Z", false);
        var old = facts.cohorts().stream().filter(c -> c.week().equals("2026-08-17")).findFirst().orElseThrow();
        assertEquals(new AnalyticsReport.Retention(2, 1), old.dayOne());
        assertEquals(new AnalyticsReport.Retention(2, 1), old.daySeven());
        assertEquals(new AnalyticsReport.Retention(2, 1), old.dayThirty());
        var newest = facts.cohorts().stream().filter(c -> c.week().equals("2026-09-21")).findFirst().orElseThrow();
        assertEquals(AnalyticsReport.Retention.EMPTY, newest.dayOne(), "today's target day is incomplete, even if someone already rejoined");
    }

    @Test void staffFiltersApplyToSessionsActionsAndSamplesWithoutInventingMissingCoverage() throws Exception {
        open(); UUID normal = UUID.randomUUID(), staff = UUID.randomUUID();
        long at = ms("2026-09-25T08:00:00Z");
        store.sessionOpened(normal, "Normal", at, true, false); store.sessionClosed(normal, at + 120_000);
        store.sessionOpened(staff, "Staff", at, true, true); store.sessionClosed(staff, at + 30_000);
        store.sample(at, 3, 2, 4, 1, 4, 60, true, 2, 1, true);
        store.sample(at + 60_000, 8, 2, 4, 1, 9, 10, false, 1, 0, false);
        var facts = read("today", "2026-09-25T12:00:00Z", true);
        assertEquals(1, facts.population().samples()); assertEquals(3, facts.population().active());
        assertEquals(1, facts.population().exitsNearLag()); assertEquals(60, facts.population().meanMspt());
        var period = AnalyticsPeriod.forChoice("today", Instant.parse("2026-09-25T12:00:00Z"), ZONE).orElseThrow();
        var stats = store.periodStats(period, period.end().toInstant(), 8, AnalyticsStoreTest.RULES, true).get();
        assertEquals(1, stats.players().unique()); assertEquals(1, stats.sessions().count());
        assertEquals(0, stats.sessions().bounces()); assertEquals(5, stats.online().peak());
        var noData = read("yesterday", "2026-09-25T12:00:00Z", false);
        assertEquals(0, noData.population().samples()); assertTrue(Double.isNaN(noData.population().meanMspt()));
    }

    @Test void markerWindowsAreEqualAndMissingPreReleaseHistoryStaysUnknown() throws Exception {
        open(); long at = ms("2026-09-24T12:00:00Z"); UUID a = UUID.randomUUID();
        store.marker("edition:start", "Startup", CREATED.toEpochMilli()).get();
        store.marker("edition:update", "Update", at).get(); store.marker("edition:update", "Duplicate", at + 1000).get();
        store.sessionOpened(a, "Player", at - 3_600_000, false); store.sessionClosed(a, at + 3_600_000);
        store.action(a, "home-saved", "before", at - 1000, false); store.action(a, "rtp-completed", "after", at + 1000, false);
        var marker = read("7d", "2026-09-25T12:00:00Z", false).markers().getFirst();
        assertEquals("Update", marker.label()); assertEquals(86_400_000L, marker.windowMillis());
        assertEquals(1, marker.beforePlayers()); assertEquals(1, marker.afterPlayers());
        assertEquals(1, marker.beforeActions()); assertEquals(1, marker.afterActions());
        var start = store.insights(AnalyticsPeriod.daily(LocalDate.of(2026, 8, 1), ZoneOffset.UTC), CREATED.plusSeconds(86400), 90, false).get();
        assertEquals(0, start.markers().getFirst().windowMillis());
    }

    @Test void rollingAlertsExcludeMinuteSamplesOutsideTheirExactWindow() throws Exception {
        open();
        var end = Instant.parse("2026-09-25T12:30:00Z").atZone(ZONE);
        var period = new AnalyticsPeriod(AnalyticsPeriod.Kind.TODAY, "alerts", end.minusDays(1), end,
                end.minusDays(8), end.minusDays(7), true);
        long start = period.start().toInstant().toEpochMilli();
        store.sample(start - 60_000, 500, 0, 0, 0, 500, 20, false, 0, 0, false);
        store.sample(start, 10, 0, 0, 0, 10, 20, false, 0, 0, false);
        store.sample(end.toInstant().toEpochMilli(), 900, 0, 0, 0, 900, 20, false, 0, 0, false);
        var stats = store.periodStats(period, end.toInstant(), 8, AnalyticsStoreTest.RULES, false).get();
        assertEquals(1, stats.online().samples()); assertEquals(10, stats.online().average());
        assertEquals(10, stats.online().peak()); assertEquals(0, stats.previousOnline().samples());
    }

    @Test void schemaOneUpgradesWithBackupAndPreservesExistingPlayers() throws Exception {
        Path database = root.resolve("analytics.db"); UUID player = UUID.randomUUID();
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + database); var statement = db.createStatement()) {
            for (String sql : AnalyticsSchema.migrations().getFirst()) statement.execute(sql);
            statement.execute("PRAGMA application_id=" + AnalyticsSchema.APPLICATION_ID); statement.execute("PRAGMA user_version=1");
            try (var q = db.prepareStatement("INSERT INTO analytics_players VALUES (?, 'Existing', ?, ?, 0)")) {
                q.setString(1, player.toString()); q.setLong(2, CREATED.toEpochMilli() - 60_000); q.setLong(3, CREATED.toEpochMilli()); q.executeUpdate();
            }
        }
        store = new AnalyticsStore(database, Clock.fixed(CREATED, ZoneOffset.UTC), Logger.getAnonymousLogger(), 64);
        var result = store.start().get();
        assertEquals(AnalyticsSchema.LATEST_VERSION, result.schemaVersion()); assertNotNull(result.backup()); assertTrue(Files.isRegularFile(result.backup()));
        assertEquals(Map.of(player, "Existing"), store.names(List.of(player)).get());
        assertEquals(CREATED, read("today", "2026-08-01T12:00:00Z", false).detailsSince());
    }

    @Test void historicalReportUsesHistoricalBalanceAndOptionalMoneyFailureLeavesDetailsAvailable() throws Exception {
        open(); var settings = AnalyticsSettingsTest.shipped();
        store.recordMoneySupply(LocalDate.of(2026, 9, 24), ms("2026-09-24T00:00:00Z"), 100).get();
        store.recordMoneySupply(LocalDate.of(2026, 9, 25), ms("2026-09-25T00:00:00Z"), 200).get();
        var ledger = org.mockito.Mockito.mock(com.shotzok.economy.money.MoneyAnalyticsService.class);
        org.mockito.Mockito.when(ledger.playerMoneySupplyCents()).thenReturn(java.util.concurrent.CompletableFuture.completedFuture(999L));
        var builder = new AnalyticsReportBuilder(store, () -> java.util.Optional.of(ledger), List::of, () -> null,
                Clock.fixed(Instant.parse("2026-09-27T12:00:00Z"), ZoneOffset.UTC));
        var report = builder.build(AnalyticsPeriod.daily(LocalDate.of(2026, 9, 24), ZONE), settings).get();
        assertEquals(200L, report.supplyNow()); assertEquals(100L, report.supplyChange());
        assertNotNull(report.insights()); assertNull(report.insights().money());
    }

    @Test void alertDeliveryStateSurvivesRestartAndIgnoresStaleAcknowledgements() throws Exception {
        open(); store.alertSent("bounce", true, 1, 1000).get();
        store.alertSent("bounce", false, 2, 2000).get(); store.alertSent("bounce", true, 1, 3000).get();
        store.close(Duration.ofSeconds(5)); open();
        assertEquals(new AnalyticsStore.AlertState(false, 2, 2000), store.alertStates().get().get("bounce"));
    }
}
