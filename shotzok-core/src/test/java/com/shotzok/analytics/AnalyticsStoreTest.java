package com.shotzok.analytics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(30)
class AnalyticsStoreTest {
    static final ZoneId ZONE = ZoneId.of("Europe/Brussels");
    static final Instant CREATED = local(2026, 9, 1, 0, 0);
    static final AnalyticsSettings.SessionRules RULES = new AnalyticsSettings.SessionRules(Duration.ofSeconds(120),
            List.of(Duration.ofMinutes(1), Duration.ofMinutes(5), Duration.ofMinutes(15), Duration.ofMinutes(60),
                    Duration.ofMinutes(180)));
    private static final UUID A = new UUID(1, 1);
    private static final UUID B = new UUID(1, 2);
    private static final UUID C = new UUID(1, 3);
    private static final UUID D = new UUID(1, 4);
    private static final UUID E = new UUID(1, 5);

    @TempDir Path directory;
    private AnalyticsStore store;

    @AfterEach
    void close() {
        if (store != null) {
            store.close(Duration.ofSeconds(5));
        }
    }

    @Test
    void newDatabaseGetsTheVersionedSchemaAndReopensWithItsData() throws Exception {
        AnalyticsStore.StartResult first = open();
        assertTrue(first.created());
        assertEquals(AnalyticsSchema.LATEST_VERSION, first.schemaVersion());
        assertEquals(CREATED, store.collectingSince());
        store.sessionOpened(A, "Alpha", ms(2026, 9, 24, 10, 0), true);
        store.sessionClosed(A, ms(2026, 9, 24, 11, 0));
        store.markReportSent("daily", "daily:2026-09-23", ms(2026, 9, 24, 9, 0)).get();
        reopen();
        assertEquals(AnalyticsSchema.APPLICATION_ID, pragma("application_id"));
        assertEquals(AnalyticsSchema.LATEST_VERSION, pragma("user_version"));
        assertEquals("wal", text("PRAGMA journal_mode"));
        assertEquals(Map.of("daily", "daily:2026-09-23"), store.lastSentReports());
        assertEquals(CREATED, store.collectingSince(), "the creation time is kept");
        assertEquals(Map.of(A, "Alpha"), store.names(List.of(A, B)).get());
        assertEquals(3_600_000L, stats(AnalyticsPeriod.daily(LocalDate.of(2026, 9, 24), ZONE),
                local(2026, 9, 25, 9, 0)).players().playtimeMillis());
    }

    @Test
    void aForeignOrNewerDatabaseIsRefusedAndLeftUntouched() throws Exception {
        Path foreign = directory.resolve("foreign.db");
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + foreign);
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE something(value TEXT)");
        }
        AnalyticsStore other = new AnalyticsStore(foreign, Clock.fixed(CREATED, ZoneOffset.UTC), quiet(), 64);
        assertThrows(ExecutionException.class, () -> other.start().get(10, TimeUnit.SECONDS));
        assertEquals(AnalyticsStore.State.FAILED, other.state());
        other.close(Duration.ofSeconds(5));
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + foreign);
             Statement statement = connection.createStatement();
             ResultSet row = statement.executeQuery("SELECT COUNT(*) FROM sqlite_schema WHERE name = 'analytics_meta'")) {
            row.next();
            assertEquals(0, row.getInt(1));
        }

        open();
        store.close(Duration.ofSeconds(5));
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database());
             Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA user_version=99");
        }
        store = new AnalyticsStore(database(), Clock.fixed(CREATED, ZoneOffset.UTC), quiet(), 64);
        assertThrows(ExecutionException.class, () -> store.start().get(10, TimeUnit.SECONDS));
        assertEquals(99, pragma("user_version"));
    }

    @Test
    void eventsBeforeTheStoreIsReadyAreRefusedWithoutThrowing() {
        store = new AnalyticsStore(database(), Clock.fixed(CREATED, ZoneOffset.UTC), quiet(), 64);
        assertFalse(store.sessionOpened(A, "Alpha", 0L, true));
        assertFalse(store.minuteTick(0L, 1, Map.of()));
        assertThrows(ExecutionException.class, () -> store.names(List.of(A)).get());
    }

    @Test
    void sessionsCountUniquePlayersPlaytimeAndNewPlayersInsideTheDay() throws Exception {
        open();
        store.sessionOpened(A, "Alpha", ms(2026, 9, 24, 10, 0), true);
        store.sessionClosed(A, ms(2026, 9, 24, 12, 30));
        // Crosses midnight: only the hour on the 24th counts.
        store.sessionOpened(B, "Bravo", ms(2026, 9, 23, 23, 0), false);
        store.sessionClosed(B, ms(2026, 9, 24, 1, 0));
        // Still online: counts until the end of the day.
        store.sessionOpened(C, "Charlie", ms(2026, 9, 24, 20, 0), false);

        AnalyticsReport.Players players = stats(AnalyticsPeriod.daily(LocalDate.of(2026, 9, 24), ZONE),
                local(2026, 9, 25, 9, 0)).players();
        assertEquals(3, players.unique());
        assertEquals(2, players.sessions(), "sessions started inside the day");
        assertEquals(Duration.ofMinutes(150 + 60 + 240).toMillis(), players.playtimeMillis());
        assertEquals(1, players.newPlayers());
        assertEquals(Duration.ofMinutes(150).toMillis(), players.averagePlaytimeMillis());

        AnalyticsStore.PeriodStats previous = stats(AnalyticsPeriod.daily(LocalDate.of(2026, 9, 24), ZONE),
                local(2026, 9, 25, 9, 0));
        assertEquals(1, previous.previousPlayers().unique(), "Bravo played on the 23rd");
        assertEquals(Duration.ofMinutes(60).toMillis(), previous.previousPlayers().playtimeMillis());
    }

    @Test
    void aCrashClosesOpenSessionsAtTheLastHeartbeatOnTheNextStart() throws Exception {
        open();
        store.sessionOpened(C, "Charlie", ms(2026, 9, 24, 20, 0), false);
        store.minuteTick(ms(2026, 9, 24, 20, 30), 1, Map.of());
        store.barrier().get();
        // No quit and no closeAllOpen: the process died.
        store.close(Duration.ofSeconds(5));

        store = new AnalyticsStore(database(), Clock.fixed(CREATED, ZoneOffset.UTC), quiet(), 64);
        AnalyticsStore.StartResult restarted = store.start().get(10, TimeUnit.SECONDS);
        assertEquals(1, restarted.recoveredSessions());
        assertFalse(restarted.created());
        AnalyticsReport.Players players = stats(AnalyticsPeriod.daily(LocalDate.of(2026, 9, 24), ZONE),
                local(2026, 9, 25, 9, 0)).players();
        assertEquals(Duration.ofMinutes(30).toMillis(), players.playtimeMillis(),
                "closed at the heartbeat, not at the restart");
        assertEquals("RECOVERED", text("SELECT closed_by FROM analytics_sessions"));

        // A clean shutdown closes everything at that moment instead.
        store.sessionOpened(C, "Charlie", ms(2026, 9, 25, 10, 0), false);
        store.closeAllOpen(ms(2026, 9, 25, 10, 45));
        reopen();
        assertEquals(0, pragmaCount("SELECT COUNT(*) FROM analytics_sessions WHERE quit_ms IS NULL"));
        assertEquals(1, pragmaCount("SELECT COUNT(*) FROM analytics_sessions WHERE closed_by = 'SHUTDOWN'"));
    }

    @Test
    void minuteSamplesBecomeHourlyPeakAverageAndAChart() throws Exception {
        open();
        store.minuteTick(ms(2026, 9, 24, 10, 0), 3, Map.of());
        store.minuteTick(ms(2026, 9, 24, 10, 1), 5, Map.of());
        store.minuteTick(ms(2026, 9, 24, 11, 15), 1, Map.of());
        store.minuteTick(ms(2026, 9, 24, 11, 16), null, Map.of());
        AnalyticsStore.PeriodStats stats = stats(AnalyticsPeriod.daily(LocalDate.of(2026, 9, 24), ZONE),
                local(2026, 9, 25, 9, 0));
        assertEquals(5, stats.online().peak());
        assertEquals(local(2026, 9, 24, 10, 0), stats.online().peakHour());
        assertEquals(3.0, stats.online().average(), 1e-9);
        assertEquals(3L, stats.online().samples(), "a null sample only writes the heartbeat");
        assertEquals(24, stats.chart().size());
        assertEquals(4.0, stats.chart().get(10).average(), 1e-9);
        assertEquals(1.0, stats.chart().get(11).average(), 1e-9);
        assertNull(stats.chart().get(12).average());
        assertEquals(Double.NaN, stats.previousOnline().average());
        assertEquals(1, pragmaCount("SELECT COUNT(*) FROM analytics_online_hourly WHERE hour_start_ms = "
                + ms(2026, 9, 24, 10, 0)), "one row per hour");
    }

    @Test
    void featureUsesAreSummedPerHourAndRankedWithThePreviousPeriod() throws Exception {
        open();
        long hour = ms(2026, 9, 24, 10, 0);
        store.minuteTick(hour, null, Map.of(new AnalyticsStore.FeatureHour(hour, "sell"), 2L,
                new AnalyticsStore.FeatureHour(hour, "auction"), 1L));
        store.minuteTick(hour + 60_000, null, Map.of(new AnalyticsStore.FeatureHour(hour, "sell"), 1L));
        long before = ms(2026, 9, 23, 18, 0);
        store.minuteTick(before, null, Map.of(new AnalyticsStore.FeatureHour(before, "sell"), 4L));
        List<AnalyticsReport.FeatureUse> features = stats(
                AnalyticsPeriod.daily(LocalDate.of(2026, 9, 24), ZONE), local(2026, 9, 25, 9, 0)).features();
        assertEquals(List.of(new AnalyticsReport.FeatureUse("sell", 3, 4),
                new AnalyticsReport.FeatureUse("auction", 1, 0)), features);
        assertEquals(1, stats(AnalyticsPeriod.daily(LocalDate.of(2026, 9, 24), ZONE),
                local(2026, 9, 25, 9, 0), 1).features().size(), "the top limit applies");
    }

    @Test
    void dayOneAndDaySevenRetentionFollowNewPlayersWhoJoinAgainOnThatDay() throws Exception {
        open();
        // D1 cohort of the 24th: new players first seen on the 23rd.
        store.sessionOpened(A, "Alpha", ms(2026, 9, 23, 10, 0), true);
        store.sessionClosed(A, ms(2026, 9, 23, 11, 0));
        store.sessionOpened(A, "Alpha", ms(2026, 9, 24, 15, 0), false);
        store.sessionClosed(A, ms(2026, 9, 24, 16, 0));
        // Played across midnight into the 24th but never joined again: not returned.
        store.sessionOpened(B, "Bravo", ms(2026, 9, 23, 23, 30), true);
        store.sessionClosed(B, ms(2026, 9, 24, 0, 30));
        // Not a new player: never part of a cohort.
        store.sessionOpened(D, "Delta", ms(2026, 9, 23, 12, 0), false);
        store.sessionOpened(D, "Delta", ms(2026, 9, 24, 12, 0), false);
        // D7 cohort of the 24th: first seen on the 17th, back on the 24th.
        store.sessionOpened(C, "Charlie", ms(2026, 9, 17, 12, 0), true);
        store.sessionClosed(C, ms(2026, 9, 17, 13, 0));
        store.sessionOpened(C, "Charlie", ms(2026, 9, 24, 20, 0), false);
        store.sessionClosed(C, ms(2026, 9, 24, 21, 0));
        // New on the 24th itself: not a cohort member for that day yet.
        store.sessionOpened(E, "Echo", ms(2026, 9, 24, 9, 0), true);

        AnalyticsReport.Players players = stats(AnalyticsPeriod.daily(LocalDate.of(2026, 9, 24), ZONE),
                local(2026, 9, 25, 9, 0)).players();
        assertEquals(new AnalyticsReport.Retention(2, 1), players.dayOne());
        assertEquals(new AnalyticsReport.Retention(1, 1), players.daySeven());
        assertEquals(1, players.newPlayers(), "only Echo is new on the 24th");

        // A weekly period collects the cohorts of all seven target days.
        AnalyticsReport.Players week = stats(AnalyticsPeriod.weekly(LocalDate.of(2026, 9, 18), ZONE),
                local(2026, 9, 25, 9, 0)).players();
        assertEquals(new AnalyticsReport.Retention(3, 1), week.dayOne(),
                "Alpha and Bravo (23rd) plus Charlie (17th, D1 on the 18th, not back)");
    }

    @Test
    void pruningDeletesOnlyRowsOlderThanTheirRetention() throws Exception {
        open();
        store.sessionOpened(A, "Alpha", ms(2026, 6, 1, 10, 0), true);
        store.sessionClosed(A, ms(2026, 6, 1, 11, 0));
        store.sessionOpened(B, "Bravo", ms(2026, 9, 20, 10, 0), false);
        store.sessionClosed(B, ms(2026, 9, 20, 11, 0));
        // Online since long ago: its player row stays while the session is open.
        store.sessionOpened(C, "Charlie", ms(2026, 5, 1, 10, 0), false);
        store.minuteTick(ms(2026, 6, 1, 10, 0), 1, Map.of(new AnalyticsStore.FeatureHour(ms(2026, 6, 1, 10, 0), "sell"), 1L));
        store.minuteTick(ms(2026, 9, 20, 10, 0), 1, Map.of());
        store.recordMoneySupply(LocalDate.of(2026, 6, 1), ms(2026, 6, 1, 0, 5), 100).get();

        long cutoff = ms(2026, 7, 1, 0, 0);
        int removed = store.prune(cutoff, cutoff).get();
        assertEquals(5, removed, "session, online hour, feature hour, money day and Alpha's player row");
        assertEquals(2, pragmaCount("SELECT COUNT(*) FROM analytics_sessions"));
        assertEquals(1, pragmaCount("SELECT COUNT(*) FROM analytics_online_hourly"));
        assertEquals(0, pragmaCount("SELECT COUNT(*) FROM analytics_feature_hourly"));
        assertEquals(Map.of(B, "Bravo", C, "Charlie"), store.names(List.of(A, B, C)).get());
    }

    @Test
    void theFirstMoneySupplyOfADayWinsAndFeedsThePeriodStart() throws Exception {
        open();
        LocalDate day = LocalDate.of(2026, 9, 24);
        assertTrue(store.recordMoneySupply(day, ms(2026, 9, 24, 0, 1), 10_000).get());
        assertFalse(store.recordMoneySupply(day, ms(2026, 9, 24, 12, 0), 99_999).get());
        assertTrue(store.hasMoneySupply(day).get());
        assertTrue(store.recordMoneySupply(day.plusDays(1), ms(2026, 9, 25, 0, 1), 12_500).get());
        AnalyticsStore.PeriodStats stats = stats(AnalyticsPeriod.daily(day, ZONE), local(2026, 9, 25, 9, 0));
        assertEquals(10_000L, stats.supplyAtStart());
        assertEquals(12_500L, stats.supplyAtEnd());
        assertNull(stats(AnalyticsPeriod.forChoice("today", local(2026, 9, 25, 9, 0), ZONE).orElseThrow(),
                local(2026, 9, 25, 9, 0)).supplyAtEnd(), "a period ending now uses the live supply");
    }

    @Test
    void sessionLengthsUseEndedSessionsAndFlagNewPlayersFirstSession() throws Exception {
        open();
        // New player: first session 30s (a bounce), second session 20 min.
        store.sessionOpened(A, "Alpha", ms(2026, 9, 24, 10, 0), true);
        store.sessionClosed(A, ms(2026, 9, 24, 10, 0) + 30_000);
        store.sessionOpened(A, "Alpha", ms(2026, 9, 24, 12, 0), false);
        store.sessionClosed(A, ms(2026, 9, 24, 12, 20));
        // Existing player: 2 h.
        store.sessionOpened(B, "Bravo", ms(2026, 9, 24, 14, 0), false);
        store.sessionClosed(B, ms(2026, 9, 24, 16, 0));
        // Crash-recovered at the heartbeat: 10 min, included.
        store.sessionOpened(C, "Charlie", ms(2026, 9, 24, 18, 0), false);
        store.minuteTick(ms(2026, 9, 24, 18, 10), 1, Map.of());
        store.barrier().get();
        store.close(Duration.ofSeconds(5));
        store = new AnalyticsStore(database(), Clock.fixed(CREATED, ZoneOffset.UTC), quiet(), 64);
        store.start().get(10, TimeUnit.SECONDS);
        // Still online at report time: left out until it ends.
        store.sessionOpened(D, "Delta", ms(2026, 9, 24, 23, 0), false);

        AnalyticsReport.Sessions sessions = stats(AnalyticsPeriod.daily(LocalDate.of(2026, 9, 24), ZONE),
                local(2026, 9, 24, 23, 30)).sessions();
        assertEquals(4, sessions.count());
        assertEquals((30_000L + 1_200_000L + 7_200_000L + 600_000L) / 4, sessions.averageMillis());
        assertEquals((600_000L + 1_200_000L) / 2, sessions.medianMillis(), "even count: mean of the middle two");
        assertEquals(List.of(1, 0, 1, 1, 1, 0), sessions.buckets());
        assertEquals(1, sessions.bounces());
        assertEquals(1, sessions.newSessions(), "only Alpha's first-ever session");
        assertEquals(1, sessions.newBounces());
    }

    @Test
    void aSessionThatJoinedAfterTheLastHeartbeatHasNoLengthAndIsNotABounce() throws Exception {
        open();
        // Measured: joined 18:00, heartbeat 18:10, crash -> 10 minutes.
        store.sessionOpened(C, "Charlie", ms(2026, 9, 24, 18, 0), false);
        store.minuteTick(ms(2026, 9, 24, 18, 10), 1, Map.of());
        // Joined after the last heartbeat: the crash time is unknown.
        store.sessionOpened(E, "Echo", ms(2026, 9, 24, 18, 10) + 30_000, false);
        store.barrier().get();
        store.close(Duration.ofSeconds(5));

        store = new AnalyticsStore(database(), Clock.fixed(local(2026, 9, 24, 19, 0), ZoneOffset.UTC), quiet(), 64);
        assertEquals(2, store.start().get(10, TimeUnit.SECONDS).recoveredSessions());
        assertEquals(String.valueOf(ms(2026, 9, 24, 19, 0)),
                text("SELECT meta_value FROM analytics_meta WHERE meta_key = 'heartbeat_ms'"),
                "startup records a heartbeat before the first minute tick");
        // Already online at startup, then another crash before any tick: also unknown.
        store.sessionOpened(A, "Alpha", ms(2026, 9, 24, 19, 0), false);
        store.barrier().get();
        store.close(Duration.ofSeconds(5));
        store = new AnalyticsStore(database(), Clock.fixed(local(2026, 9, 24, 20, 0), ZoneOffset.UTC), quiet(), 64);
        assertEquals(1, store.start().get(10, TimeUnit.SECONDS).recoveredSessions());

        AnalyticsStore.PeriodStats stats = stats(AnalyticsPeriod.daily(LocalDate.of(2026, 9, 24), ZONE),
                local(2026, 9, 25, 9, 0));
        assertEquals(1, stats.sessions().count(), "only Charlie's session has a known length");
        assertEquals(0, stats.sessions().bounces(), "unknown lengths are not 0 ms bounces");
        assertEquals(600_000L, stats.sessions().averageMillis());
        assertEquals(3, stats.players().unique(), "they still played");

        AnalyticsStore.PlayerStats echo = store.playerStats(E, "Echo", ms(2026, 9, 25, 9, 0)).get().orElseThrow();
        assertEquals(1, echo.closedSessions());
        assertEquals(0, echo.measuredSessions());
        assertEquals(-1L, PlayerSummary.of(echo, false, ms(2026, 9, 25, 9, 0)).averageMillis(),
                "no average from a session of unknown length");
    }

    @Test
    void closeReleasesTheConnectionEvenWhenTheCloseTaskIsRejected() throws Exception {
        store = new AnalyticsStore(database(), Clock.fixed(CREATED, ZoneOffset.UTC), quiet(), 1);
        store.start().get(10, TimeUnit.SECONDS);
        var executorField = AnalyticsStore.class.getDeclaredField("executor");
        executorField.setAccessible(true);
        var executor = (java.util.concurrent.ThreadPoolExecutor) executorField.get(store);
        var connectionField = AnalyticsStore.class.getDeclaredField("connection");
        connectionField.setAccessible(true);
        Connection connection = (Connection) connectionField.get(store);
        var running = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        executor.execute(() -> {
            running.countDown();
            try {
                release.await();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        running.await();
        executor.execute(() -> { });
        Thread releaser = new Thread(() -> {
            try {
                Thread.sleep(200);
            } catch (InterruptedException ignored) {
                // Released below either way.
            }
            release.countDown();
        });
        releaser.start();
        assertTrue(store.close(Duration.ofSeconds(5)), "the queue drains");
        releaser.join();
        assertTrue(connection.isClosed(), "closed although the close task could not be queued");
        assertNull(connectionField.get(store));
        store = null;
    }

    @Test
    void aPlayerLookupFindsByUuidOrLastKnownNameAndSeparatesTheOpenSession() throws Exception {
        open();
        store.sessionOpened(A, "Alpha", ms(2026, 9, 1, 10, 0), true);
        store.sessionClosed(A, ms(2026, 9, 1, 11, 0));
        store.sessionOpened(A, "AlphaRenamed", ms(2026, 9, 20, 10, 0), false);
        store.sessionClosed(A, ms(2026, 9, 20, 10, 30));
        store.sessionOpened(A, "AlphaRenamed", ms(2026, 9, 24, 20, 0), false);
        long now = ms(2026, 9, 24, 21, 0);

        AnalyticsStore.PlayerStats byName = store.playerStats(null, "alpharenamed", now).get().orElseThrow();
        assertEquals(A, byName.player());
        assertEquals("AlphaRenamed", byName.name());
        assertEquals(ms(2026, 9, 1, 10, 0), byName.firstSeenMs());
        assertEquals(2, byName.closedSessions());
        assertEquals(Duration.ofMinutes(90).toMillis(), byName.closedPlaytimeMs());
        assertEquals(Duration.ofMinutes(60).toMillis(), byName.longestMs());
        assertEquals(ms(2026, 9, 20, 10, 30), byName.lastQuitMs());
        assertEquals(1, byName.recentClosed());
        assertEquals(ms(2026, 9, 24, 20, 0), byName.openJoinMs());
        assertEquals(A, store.playerStats(A, "SomethingElse", now).get().orElseThrow().player(), "the UUID wins");
        assertTrue(store.playerStats(null, "Nobody", now).get().isEmpty());

        PlayerSummary visible = PlayerSummary.of(byName, true, now);
        assertTrue(visible.onlineNow());
        assertEquals(3, visible.sessions());
        assertEquals(2, visible.recentSessions());
        assertEquals(Duration.ofMinutes(150).toMillis(), visible.playtimeMillis(), "the open session counts up to now");
        assertEquals(Duration.ofMinutes(45).toMillis(), visible.averageMillis(), "average and longest use ended sessions");

        PlayerSummary hidden = PlayerSummary.of(byName, false, now);
        assertFalse(hidden.onlineNow(), "a vanished player is not shown online");
        assertEquals(2, hidden.sessions());
        assertEquals(Duration.ofMinutes(90).toMillis(), hidden.playtimeMillis());
        assertEquals(local(2026, 9, 20, 10, 30), hidden.lastSeen(), "last seen is the last quit, not the hidden join");
    }

    @Test
    void theDatabaseHoldsNoAddressOrChatColumns() throws Exception {
        open();
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database());
             Statement statement = connection.createStatement();
             ResultSet row = statement.executeQuery(
                     "SELECT group_concat(sql, ' ') FROM sqlite_schema WHERE type = 'table'")) {
            row.next();
            String schema = row.getString(1).toLowerCase(java.util.Locale.ROOT);
            assertFalse(schema.contains("ip"), schema);
            assertFalse(schema.contains("address"));
            assertFalse(schema.contains("message"));
            assertFalse(schema.contains("chat"));
        }
    }

    // ------------------------------------------------------------------ helpers

    private AnalyticsStore.StartResult open() throws Exception {
        store = new AnalyticsStore(database(), Clock.fixed(CREATED, ZoneOffset.UTC), quiet(), 256);
        AnalyticsStore.StartResult result = store.start().get(10, TimeUnit.SECONDS);
        assertTrue(store.ready());
        return result;
    }

    private void reopen() throws Exception {
        store.barrier().get();
        store.close(Duration.ofSeconds(5));
        store = new AnalyticsStore(database(), Clock.fixed(Instant.now(), ZoneOffset.UTC), quiet(), 256);
        assertNotNull(store.start().get(10, TimeUnit.SECONDS));
    }

    private AnalyticsStore.PeriodStats stats(AnalyticsPeriod period, Instant now) throws Exception {
        return stats(period, now, 8);
    }

    private AnalyticsStore.PeriodStats stats(AnalyticsPeriod period, Instant now, int top) throws Exception {
        return store.periodStats(period, now, top, RULES).get(10, TimeUnit.SECONDS);
    }

    private Path database() {
        return directory.resolve("analytics").resolve("analytics.db");
    }

    private int pragma(String name) throws Exception {
        return pragmaCount("PRAGMA " + name);
    }

    private int pragmaCount(String sql) throws Exception {
        if (store.ready()) {
            store.barrier().get();
        }
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database());
             Statement statement = connection.createStatement();
             ResultSet row = statement.executeQuery(sql)) {
            row.next();
            return row.getInt(1);
        }
    }

    private String text(String sql) throws Exception {
        if (store.ready()) {
            store.barrier().get();
        }
        assertTrue(Files.exists(database()));
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database());
             Statement statement = connection.createStatement();
             ResultSet row = statement.executeQuery(sql)) {
            row.next();
            return row.getString(1);
        }
    }

    static Instant local(int year, int month, int day, int hour, int minute) {
        return LocalDateTime.of(year, month, day, hour, minute).atZone(ZONE).toInstant();
    }

    static long ms(int year, int month, int day, int hour, int minute) {
        return local(year, month, day, hour, minute).toEpochMilli();
    }

    static Logger quiet() {
        Logger logger = Logger.getAnonymousLogger();
        logger.setLevel(Level.OFF);
        return logger;
    }
}
