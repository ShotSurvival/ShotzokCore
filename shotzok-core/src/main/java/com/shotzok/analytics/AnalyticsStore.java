package com.shotzok.analytics;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteConnection;
import org.sqlite.SQLiteOpenMode;

/**
 * The analytics database: one SQLite file, one connection, one writer thread.
 *
 * <p>Every read and write runs on the single worker, in submission order, so
 * there is never a second writer. The queue is bounded: the main thread only
 * offers small events and never waits; when the queue is full an event is
 * dropped and counted instead of blocking the server. Nothing in here touches
 * Bukkit.
 *
 * <p>Crash recovery: every minute tick records a heartbeat. On the next start,
 * sessions still open (the server stopped without a quit) are closed at that
 * last heartbeat, never later, so a crash cannot inflate playtime.
 */
final class AnalyticsStore {
    enum State { NEW, STARTING, READY, FAILED, CLOSED }

    static final long HOUR_MILLIS = 3_600_000L;
    /**
     * SQL condition for an ended session whose length is known. A session recovered after a
     * crash is closed at the last heartbeat; one that joined at or after that heartbeat has
     * no measured length (its quit equals its join) and is left out of every length and
     * bounce statistic instead of counting as a 0 ms bounce. It still counts as played.
     */
    static final String MEASURED = measured("");

    /** {@link #MEASURED} for a session table referenced as {@code prefix} (e.g. "session."). */
    static String measured(String prefix) {
        return "NOT (" + prefix + "closed_by = 'RECOVERED' AND " + prefix + "quit_ms = " + prefix + "join_ms)";
    }
    static final int DEFAULT_QUEUE_CAPACITY = 4_096;
    private static final int BUSY_TIMEOUT_MILLIS = 5_000;
    private static final int BACKUPS_KEPT = 3;
    private static final DateTimeFormatter BACKUP_STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);

    private final Path database;
    private final Clock clock;
    private final Logger logger;
    private final ThreadPoolExecutor executor;
    private final AtomicReference<State> state = new AtomicReference<>(State.NEW);
    private final Map<String, String> lastSent = new ConcurrentHashMap<>();
    private final AtomicLong dropped = new AtomicLong();
    private volatile long collectingSinceMs;
    private volatile long detailsSinceMs;
    private volatile long lastWarningMs;
    /** Owned by the worker thread only. */
    private Connection connection;

    /** Command uses of one feature in one hour. */
    record FeatureHour(long hourStartMs, String feature) {
    }

    /** What the store found and repaired while opening. */
    record StartResult(int schemaVersion, boolean created, int recoveredSessions, Path backup) {
    }

    /** Everything the report needs from this database for one period. */
    record PeriodStats(
            AnalyticsReport.Players players,
            AnalyticsReport.Players previousPlayers,
            AnalyticsReport.Online online,
            AnalyticsReport.Online previousOnline,
            AnalyticsReport.Sessions sessions,
            AnalyticsReport.Sessions previousSessions,
            List<AnalyticsReport.HourPoint> chart,
            List<AnalyticsReport.FeatureUse> features,
            Long supplyAtStart,
            Long supplyAtEnd
    ) {
    }

    AnalyticsStore(Path database, Clock clock, Logger logger, int queueCapacity) {
        this.database = Objects.requireNonNull(database, "database").toAbsolutePath().normalize();
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.executor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(queueCapacity), runnable -> {
                    Thread thread = new Thread(runnable, "shotzok-analytics");
                    thread.setDaemon(true);
                    return thread;
                }, new ThreadPoolExecutor.AbortPolicy());
    }

    State state() {
        return state.get();
    }

    boolean ready() {
        return state.get() == State.READY;
    }

    long droppedEvents() {
        return dropped.get();
    }

    /** When this database was created; reports for earlier periods are never sent. */
    Instant collectingSince() {
        return Instant.ofEpochMilli(collectingSinceMs);
    }

    /** The period key last recorded as sent, per report kind. */
    Map<String, String> lastSentReports() {
        return Map.copyOf(lastSent);
    }

    CompletableFuture<StartResult> start() {
        if (!state.compareAndSet(State.NEW, State.STARTING)) {
            return CompletableFuture.failedFuture(new IllegalStateException("already started"));
        }
        return submit(() -> {
            try {
                StartResult result = open();
                state.set(State.READY);
                return result;
            } catch (Exception failure) {
                state.set(State.FAILED);
                closeQuietly();
                throw failure;
            }
        });
    }

    // ------------------------------------------------------------------ writes

    boolean sessionOpened(UUID player, String name, long joinMs, boolean newPlayer) {
        return sessionOpened(player, name, joinMs, newPlayer, false);
    }

    boolean sessionOpened(UUID player, String name, long joinMs, boolean newPlayer, boolean staff) {
        Objects.requireNonNull(player, "player");
        String safeName = name == null ? "" : name.length() > 64 ? name.substring(0, 64) : name;
        return offer("session open", () -> transaction(() -> {
            try (PreparedStatement close = connection.prepareStatement("""
                    UPDATE analytics_sessions SET quit_ms = MAX(join_ms, ?), closed_by = 'REJOIN'
                    WHERE player_uuid = ? AND quit_ms IS NULL
                    """)) {
                close.setLong(1, joinMs);
                close.setString(2, player.toString());
                close.executeUpdate();
            }
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO analytics_sessions(player_uuid, join_ms, staff) VALUES (?, ?, ?)")) {
                insert.setString(1, player.toString());
                insert.setLong(2, joinMs);
                insert.setInt(3, staff ? 1 : 0);
                insert.executeUpdate();
            }
            try (PreparedStatement seen = connection.prepareStatement("""
                    INSERT INTO analytics_players(player_uuid, last_name, first_seen_ms, last_seen_ms, new_player, staff)
                    VALUES (?, ?, ?, ?, ?, ?)
                    ON CONFLICT(player_uuid) DO UPDATE SET
                        last_name = excluded.last_name,
                        last_seen_ms = MAX(analytics_players.last_seen_ms, excluded.last_seen_ms)
                    """)) {
                seen.setString(1, player.toString());
                seen.setString(2, safeName);
                seen.setLong(3, joinMs);
                seen.setLong(4, joinMs);
                seen.setInt(5, newPlayer ? 1 : 0);
                seen.setInt(6, staff ? 1 : 0);
                seen.executeUpdate();
            }
            return null;
        }));
    }

    boolean sessionClosed(UUID player, long quitMs) {
        Objects.requireNonNull(player, "player");
        return offer("session close", () -> transaction(() -> {
            try (PreparedStatement close = connection.prepareStatement("""
                    UPDATE analytics_sessions SET quit_ms = MAX(join_ms, ?), closed_by = 'QUIT'
                    WHERE player_uuid = ? AND quit_ms IS NULL
                    """)) {
                close.setLong(1, quitMs);
                close.setString(2, player.toString());
                close.executeUpdate();
            }
            try (PreparedStatement seen = connection.prepareStatement("""
                    UPDATE analytics_players SET last_seen_ms = MAX(last_seen_ms, ?)
                    WHERE player_uuid = ?
                    """)) {
                seen.setLong(1, quitMs);
                seen.setString(2, player.toString());
                seen.executeUpdate();
            }
            return null;
        }));
    }

    /**
     * The once-a-minute write: one online sample (null skips it), the command
     * counts gathered since the last tick and the heartbeat, in one transaction.
     */
    boolean minuteTick(long nowMs, Integer online, Map<FeatureHour, Long> uses) {
        Map<FeatureHour, Long> counts = Map.copyOf(uses);
        return offer("minute tick", () -> transaction(() -> {
            if (online != null) {
                try (PreparedStatement sample = connection.prepareStatement("""
                        INSERT INTO analytics_online_hourly(hour_start_ms, samples, online_sum, online_peak)
                        VALUES (?, 1, ?, ?)
                        ON CONFLICT(hour_start_ms) DO UPDATE SET
                            samples = samples + 1,
                            online_sum = online_sum + excluded.online_sum,
                            online_peak = MAX(online_peak, excluded.online_peak)
                        """)) {
                    sample.setLong(1, hourStart(nowMs));
                    sample.setLong(2, Math.max(0, online));
                    sample.setLong(3, Math.max(0, online));
                    sample.executeUpdate();
                }
            }
            if (!counts.isEmpty()) {
                try (PreparedStatement use = connection.prepareStatement("""
                        INSERT INTO analytics_feature_hourly(hour_start_ms, feature, uses)
                        VALUES (?, ?, ?)
                        ON CONFLICT(hour_start_ms, feature) DO UPDATE SET uses = uses + excluded.uses
                        """)) {
                    for (Map.Entry<FeatureHour, Long> entry : counts.entrySet()) {
                        if (entry.getValue() <= 0L) {
                            continue;
                        }
                        use.setLong(1, hourStart(entry.getKey().hourStartMs()));
                        use.setString(2, entry.getKey().feature());
                        use.setLong(3, entry.getValue());
                        use.addBatch();
                    }
                    use.executeBatch();
                }
            }
            putMeta("heartbeat_ms", Long.toString(nowMs));
            return null;
        }));
    }

    /** Clean shutdown: every open session ends now. */
    boolean closeAllOpen(long nowMs) {
        return offer("shutdown", () -> transaction(() -> {
            try (PreparedStatement close = connection.prepareStatement("""
                    UPDATE analytics_sessions SET quit_ms = MAX(join_ms, ?), closed_by = 'SHUTDOWN'
                    WHERE quit_ms IS NULL
                    """)) {
                close.setLong(1, nowMs);
                close.executeUpdate();
            }
            putMeta("heartbeat_ms", Long.toString(nowMs));
            return null;
        }));
    }

    /** The first Money supply captured on {@code day} wins; later calls are no-ops. */
    CompletableFuture<Boolean> recordMoneySupply(LocalDate day, long capturedMs, long cents) {
        return submitReady(() -> {
            try (PreparedStatement insert = connection.prepareStatement("""
                    INSERT OR IGNORE INTO analytics_money_daily(day, captured_at_ms, supply_cents)
                    VALUES (?, ?, ?)
                    """)) {
                insert.setString(1, day.toString());
                insert.setLong(2, capturedMs);
                insert.setLong(3, cents);
                return insert.executeUpdate() == 1;
            }
        });
    }

    CompletableFuture<Boolean> hasMoneySupply(LocalDate day) {
        return submitReady(() -> supplyOn(day) != null);
    }

    /** Deletes data older than the retention cut-offs; returns the rows removed. */
    CompletableFuture<Integer> prune(long sessionsBeforeMs, long aggregatesBeforeMs) {
        return submitReady(() -> transaction(() -> {
            int removed = 0;
            removed += delete("DELETE FROM analytics_actions WHERE occurred_ms < ?", sessionsBeforeMs);
            removed += delete("DELETE FROM analytics_samples WHERE sampled_ms < ?", sessionsBeforeMs);
            removed += delete("DELETE FROM analytics_milestones WHERE first_ms < ?", aggregatesBeforeMs);
            removed += delete("DELETE FROM analytics_markers WHERE occurred_ms < ?", aggregatesBeforeMs);
            removed += delete("DELETE FROM analytics_sessions WHERE quit_ms IS NOT NULL AND quit_ms < ?",
                    sessionsBeforeMs);
            removed += delete("DELETE FROM analytics_online_hourly WHERE hour_start_ms < ?",
                    aggregatesBeforeMs);
            removed += delete("DELETE FROM analytics_feature_hourly WHERE hour_start_ms < ?",
                    aggregatesBeforeMs);
            removed += delete("DELETE FROM analytics_money_daily WHERE captured_at_ms < ?",
                    aggregatesBeforeMs);
            removed += delete("""
                    DELETE FROM analytics_players
                    WHERE last_seen_ms < ?
                      AND NOT EXISTS (
                          SELECT 1 FROM analytics_sessions open_session
                          WHERE open_session.player_uuid = analytics_players.player_uuid
                            AND open_session.quit_ms IS NULL)
                    """, aggregatesBeforeMs);
            return removed;
        }));
    }

    /** Records a report as sent; the in-memory copy changes only after the commit. */
    CompletableFuture<Void> markReportSent(String kind, String periodKey, long sentMs) {
        return submitReady(() -> {
            try (PreparedStatement upsert = connection.prepareStatement("""
                    INSERT INTO analytics_reports(report_kind, period_key, sent_at_ms) VALUES (?, ?, ?)
                    ON CONFLICT(report_kind) DO UPDATE SET
                        period_key = excluded.period_key,
                        sent_at_ms = excluded.sent_at_ms
                    """)) {
                upsert.setString(1, kind);
                upsert.setString(2, periodKey);
                upsert.setLong(3, sentMs);
                upsert.executeUpdate();
            }
            lastSent.put(kind, periodKey);
            return null;
        });
    }

    // ------------------------------------------------------------------- reads

    boolean action(UUID player, String action, String eventId, long at, boolean staff) {
        if (!action.matches("[a-z0-9][a-z0-9_-]{0,63}") || eventId.length() > 100 || eventId.isBlank())
            throw new IllegalArgumentException("Invalid analytics action");
        return offer("action", () -> transaction(() -> {
            try (var q = connection.prepareStatement("INSERT OR IGNORE INTO analytics_actions VALUES (?, ?, ?, ?, ?)")) {
                q.setString(1, eventId); q.setString(2, player.toString()); q.setString(3, action);
                q.setLong(4, at); q.setInt(5, staff ? 1 : 0);
                if (q.executeUpdate() == 0) return null;
            }
            if (List.of("rtp-completed", "sell-completed", "home-saved").contains(action)) {
                try (var q = connection.prepareStatement("""
                        INSERT INTO analytics_milestones VALUES (?, ?, ?) ON CONFLICT(player_uuid, action)
                        DO UPDATE SET first_ms = MIN(first_ms, excluded.first_ms)
                        """)) {
                    q.setString(1, player.toString()); q.setString(2, action); q.setLong(3, at); q.executeUpdate();
                }
            }
            return null;
        }));
    }

    /** A sample without ping data; its ping columns stay NULL (unknown). */
    boolean sample(long at, int active, int idle, int staff, int fresh, int returning,
                   double mspt, boolean lag, int exits, int lagExits, boolean staffExcluded) {
        return sample(at, active, idle, staff, fresh, returning, mspt, lag, exits, lagExits, staffExcluded, null, 0);
    }

    /**
     * @param ping      this minute's ping summary; null stores the minute as ping-unknown
     * @param pingExits exits within two minutes after a high-ping minute (subset of {@code exits})
     */
    boolean sample(long at, int active, int idle, int staff, int fresh, int returning,
                   double mspt, boolean lag, int exits, int lagExits, boolean staffExcluded,
                   PingSample ping, int pingExits) {
        if (!Double.isFinite(mspt) || mspt < 0) return false;
        return offer("activity sample", () -> {
            try (var q = connection.prepareStatement("""
                    INSERT OR IGNORE INTO analytics_samples(sampled_ms, active, idle, staff, fresh, returning_players,
                        mspt, lag, exits, lag_exits, staff_excluded, ping_players, ping_mean, ping_p95, ping_max,
                        ping_high, ping_high_ms, ping_exits) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """)) {
                q.setLong(1, at); q.setInt(2, active); q.setInt(3, idle); q.setInt(4, staff);
                q.setInt(5, fresh); q.setInt(6, returning); q.setDouble(7, mspt); q.setInt(8, lag ? 1 : 0);
                q.setInt(9, exits); q.setInt(10, lagExits); q.setInt(11, staffExcluded ? 1 : 0);
                boolean measured = ping != null && ping.players() > 0;
                if (ping == null) for (int column = 12; column <= 18; column++) q.setNull(column, java.sql.Types.NULL);
                else {
                    q.setInt(12, ping.players());
                    if (measured) { q.setDouble(13, ping.meanMs()); q.setInt(14, ping.p95Ms()); q.setInt(15, ping.maxMs()); }
                    else for (int column = 13; column <= 15; column++) q.setNull(column, java.sql.Types.NULL);
                    q.setInt(16, ping.highPlayers()); q.setInt(17, ping.highMs());
                    q.setInt(18, Math.max(0, Math.min(exits, pingExits)));
                }
                q.executeUpdate(); return null;
            }
        });
    }

    CompletableFuture<Void> marker(String key, String label, long at) {
        return submitReady(() -> {
            try (var q = connection.prepareStatement("INSERT OR IGNORE INTO analytics_markers VALUES (?, ?, ?)")) {
                q.setString(1, key); q.setString(2, label); q.setLong(3, at); q.executeUpdate(); return null;
            }
        });
    }

    CompletableFuture<AnalyticsInsights> insights(AnalyticsPeriod period, Instant now, int kept, boolean excludeStaff) {
        return submitReady(() -> AnalyticsInsightQueries.read(connection, period, now, collectingSince(),
                Instant.ofEpochMilli(detailsSinceMs), droppedEvents(), kept, excludeStaff));
    }

    record AlertState(boolean active, long revision, long sentMs) { }

    CompletableFuture<Map<String, AlertState>> alertStates() {
        return submitReady(() -> {
            Map<String, AlertState> states = new HashMap<>();
            try (var q = connection.prepareStatement("SELECT * FROM analytics_alerts"); var r = q.executeQuery()) {
                while (r.next()) states.put(r.getString(1), new AlertState(r.getInt(2) == 1, r.getLong(3), r.getLong(4)));
            }
            return Map.copyOf(states);
        });
    }

    CompletableFuture<Void> alertSent(String key, boolean active, long revision, long at) {
        return submitReady(() -> {
            try (var q = connection.prepareStatement("""
                    INSERT INTO analytics_alerts VALUES (?, ?, ?, ?) ON CONFLICT(alert_key) DO UPDATE SET
                    active = excluded.active, revision = excluded.revision, sent_ms = excluded.sent_ms
                    WHERE excluded.revision > analytics_alerts.revision
                    """)) {
                q.setString(1, key); q.setInt(2, active ? 1 : 0); q.setLong(3, revision); q.setLong(4, at);
                q.executeUpdate(); return null;
            }
        });
    }

    /** A player's kept activity, before any vanish decision. Nullable fields mean "none". */
    /** @param measuredSessions ended sessions with a known length (see {@link #MEASURED}) */
    record PlayerStats(UUID player, String name, long firstSeenMs, int closedSessions, long closedPlaytimeMs,
                       long longestMs, Long lastQuitMs, int recentClosed, Long openJoinMs, int measuredSessions) {
    }

    CompletableFuture<PeriodStats> periodStats(AnalyticsPeriod period, Instant now, int topFeatures,
                                               AnalyticsSettings.SessionRules rules) {
        return periodStats(period, now, topFeatures, rules, false);
    }

    CompletableFuture<PeriodStats> periodStats(AnalyticsPeriod period, Instant now, int topFeatures,
                                               AnalyticsSettings.SessionRules rules, boolean excludeStaff) {
        return submitReady(() -> {
            long nowMs = now.toEpochMilli();
            long start = period.start().toInstant().toEpochMilli();
            long end = Math.min(period.end().toInstant().toEpochMilli(), nowMs);
            long previousStart = period.previousStart().toInstant().toEpochMilli();
            long previousEnd = Math.min(period.previousEnd().toInstant().toEpochMilli(), nowMs);
            ZoneId zone = period.zone();
            AnalyticsReport.Players players = players(start, end, nowMs, zone, excludeStaff);
            AnalyticsReport.Players previous = players(previousStart, previousEnd, nowMs, zone, excludeStaff);
            List<AnalyticsReport.HourPoint> chart = period.hourlyChart() && !excludeStaff
                    ? chart(start, end) : List.of();
            Long supplyAtStart = supplyOn(period.start().toLocalDate());
            Long supplyAtEnd = period.endsNow() ? null : supplyOn(period.end().toLocalDate());
            // Rolling alert windows can start mid-hour: hourly aggregates include samples outside
            // that window. Compare exact minute samples under the same staff policy instead.
            boolean minuteSamples = excludeStaff || period.key().equals("alerts");
            return new PeriodStats(players, previous, minuteSamples ? sampledOnline(start, end, excludeStaff) : online(start, end),
                    minuteSamples ? sampledOnline(previousStart, previousEnd, excludeStaff) : online(previousStart, previousEnd),
                    SessionLengths.summarize(sessionSamples(start, end, excludeStaff), rules),
                    SessionLengths.summarize(sessionSamples(previousStart, previousEnd, excludeStaff), rules),
                    chart, excludeStaff ? filteredFeatures(start, end, previousStart, previousEnd, topFeatures)
                            : features(start, end, previousStart, previousEnd, topFeatures),
                    supplyAtStart, supplyAtEnd);
        });
    }

    /**
     * A player's kept activity, found by UUID when the server knows the name,
     * otherwise by the last known name (case-insensitive, most recently seen).
     */
    CompletableFuture<java.util.Optional<PlayerStats>> playerStats(UUID knownId, String name, long nowMs) {
        return submitReady(() -> {
            String uuid = null;
            String lastName = null;
            long firstSeen = 0L;
            if (knownId != null) {
                try (PreparedStatement select = connection.prepareStatement(
                        "SELECT player_uuid, last_name, first_seen_ms FROM analytics_players WHERE player_uuid = ?")) {
                    select.setString(1, knownId.toString());
                    try (ResultSet row = select.executeQuery()) {
                        if (row.next()) {
                            uuid = row.getString(1);
                            lastName = row.getString(2);
                            firstSeen = row.getLong(3);
                        }
                    }
                }
            }
            if (uuid == null) {
                try (PreparedStatement select = connection.prepareStatement("""
                        SELECT player_uuid, last_name, first_seen_ms FROM analytics_players
                        WHERE last_name = ? COLLATE NOCASE
                        ORDER BY last_seen_ms DESC LIMIT 1
                        """)) {
                    select.setString(1, name);
                    try (ResultSet row = select.executeQuery()) {
                        if (!row.next()) {
                            return java.util.Optional.<PlayerStats>empty();
                        }
                        uuid = row.getString(1);
                        lastName = row.getString(2);
                        firstSeen = row.getLong(3);
                    }
                }
            }
            int sessions;
            long playtime;
            long longest;
            Long lastQuit;
            int recent;
            int measured;
            try (PreparedStatement select = connection.prepareStatement("""
                    SELECT COUNT(*), COALESCE(SUM(quit_ms - join_ms), 0), COALESCE(MAX(quit_ms - join_ms), 0),
                           MAX(quit_ms), COALESCE(SUM(CASE WHEN join_ms >= ? THEN 1 ELSE 0 END), 0),
                           COALESCE(SUM(CASE WHEN %s THEN 1 ELSE 0 END), 0)
                    FROM analytics_sessions WHERE player_uuid = ? AND quit_ms IS NOT NULL
                    """.formatted(MEASURED))) {
                select.setLong(1, nowMs - 7L * 86_400_000L);
                select.setString(2, uuid);
                try (ResultSet row = select.executeQuery()) {
                    row.next();
                    sessions = row.getInt(1);
                    playtime = row.getLong(2);
                    longest = row.getLong(3);
                    long quit = row.getLong(4);
                    lastQuit = row.wasNull() ? null : quit;
                    recent = row.getInt(5);
                    measured = row.getInt(6);
                }
            }
            Long openJoin = null;
            try (PreparedStatement select = connection.prepareStatement("""
                    SELECT MAX(join_ms) FROM analytics_sessions WHERE player_uuid = ? AND quit_ms IS NULL
                    """)) {
                select.setString(1, uuid);
                try (ResultSet row = select.executeQuery()) {
                    if (row.next()) {
                        long join = row.getLong(1);
                        openJoin = row.wasNull() ? null : join;
                    }
                }
            }
            return java.util.Optional.of(new PlayerStats(UUID.fromString(uuid), lastName, firstSeen, sessions,
                    playtime, longest, lastQuit, recent, openJoin, measured));
        });
    }

    /** Last known names; UUIDs without a row are left out. */
    CompletableFuture<Map<UUID, String>> names(Collection<UUID> players) {
        List<UUID> requested = List.copyOf(players);
        if (requested.isEmpty()) {
            return CompletableFuture.completedFuture(Map.of());
        }
        return submitReady(() -> {
            Map<UUID, String> names = new HashMap<>();
            try (PreparedStatement select = connection.prepareStatement(
                    "SELECT last_name FROM analytics_players WHERE player_uuid = ?")) {
                for (UUID player : requested) {
                    select.setString(1, player.toString());
                    try (ResultSet row = select.executeQuery()) {
                        if (row.next() && !row.getString(1).isBlank()) {
                            names.put(player, row.getString(1));
                        }
                    }
                }
            }
            return Map.copyOf(names);
        });
    }

    /** Completes once every event queued before it has been written. */
    CompletableFuture<Void> barrier() {
        return submitReady(() -> null);
    }

    // ---------------------------------------------------------------- lifecycle

    /**
     * Stops accepting work, lets queued events finish (up to {@code timeout})
     * and closes the connection on the worker.
     */
    boolean close(Duration timeout) {
        State previous = state.getAndSet(State.CLOSED);
        if (previous == State.CLOSED) {
            return true;
        }
        try {
            executor.execute(this::closeQuietly);
        } catch (RejectedExecutionException full) {
            // The queue is full; shutdown below still drains it, and the connection is
            // closed here once the worker has stopped.
        }
        executor.shutdown();
        try {
            boolean done = executor.awaitTermination(timeout.toMillis(), TimeUnit.MILLISECONDS);
            if (!done) {
                logger.warning("Analytics storage did not finish within " + timeout.toSeconds()
                        + "s; the last queued events are dropped. The database stays consistent.");
                executor.shutdownNow();
                // The queued close task was discarded with the rest; wait briefly for the
                // running task so the connection is not closed underneath it.
                if (!executor.awaitTermination(1, TimeUnit.SECONDS)) {
                    logger.warning("Analytics storage is still busy; its connection is released at exit.");
                    return false;
                }
            }
            // The worker has terminated (happens-before this read): close whatever it left open.
            closeQuietly();
            return done;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            executor.shutdownNow();
            return false;
        }
    }

    // ----------------------------------------------------------------- queries

    private AnalyticsReport.Players players(long start, long end, long now, ZoneId zone, boolean excludeStaff) throws SQLException {
        if (end <= start) {
            return AnalyticsReport.Players.EMPTY;
        }
        int unique;
        int sessions;
        long playtime;
        try (PreparedStatement select = connection.prepareStatement("""
                SELECT COUNT(DISTINCT player_uuid),
                       COALESCE(SUM(CASE WHEN join_ms >= ?1 THEN 1 ELSE 0 END), 0),
                       COALESCE(SUM(MAX(0, MIN(COALESCE(quit_ms, ?3), ?2) - MAX(join_ms, ?1))), 0)
                FROM analytics_sessions
                WHERE join_ms < ?2 AND COALESCE(quit_ms, ?3) > ?1
                """ + (excludeStaff ? " AND staff = 0" : ""))) {
            select.setLong(1, start);
            select.setLong(2, end);
            select.setLong(3, now);
            try (ResultSet row = select.executeQuery()) {
                row.next();
                unique = row.getInt(1);
                sessions = row.getInt(2);
                playtime = row.getLong(3);
            }
        }
        int newPlayers;
        try (PreparedStatement select = connection.prepareStatement("""
                SELECT COUNT(*) FROM analytics_players
                WHERE new_player = 1 AND first_seen_ms >= ? AND first_seen_ms < ?
                """ + (excludeStaff ? " AND staff = 0" : ""))) {
            select.setLong(1, start);
            select.setLong(2, end);
            try (ResultSet row = select.executeQuery()) {
                row.next();
                newPlayers = row.getInt(1);
            }
        }
        return new AnalyticsReport.Players(unique, newPlayers, sessions, playtime,
                retention(start, end, zone, 1, excludeStaff), retention(start, end, zone, 7, excludeStaff));
    }

    /**
     * Of the new players whose day {@code days} after their first day falls in
     * {@code [start, end)}, how many joined again on that day.
     */
    private AnalyticsReport.Retention retention(long start, long end, ZoneId zone, int days, boolean excludeStaff)
            throws SQLException {
        LocalDate firstTarget = Instant.ofEpochMilli(start).atZone(zone).toLocalDate();
        LocalDate lastTarget = Instant.ofEpochMilli(end - 1).atZone(zone).toLocalDate();
        long cohortFrom = firstTarget.minusDays(days).atStartOfDay(zone).toInstant().toEpochMilli();
        long cohortTo = lastTarget.minusDays(days - 1L).atStartOfDay(zone).toInstant().toEpochMilli();
        int cohort = 0;
        int returned = 0;
        try (PreparedStatement candidates = connection.prepareStatement("""
                SELECT player_uuid, first_seen_ms FROM analytics_players
                WHERE new_player = 1 AND first_seen_ms >= ? AND first_seen_ms < ?
                """ + (excludeStaff ? " AND staff = 0" : ""));
             PreparedStatement rejoined = connection.prepareStatement("""
                SELECT 1 FROM analytics_sessions
                WHERE player_uuid = ? AND join_ms >= ? AND join_ms < ?
                """ + (excludeStaff ? " AND staff = 0" : "") + " LIMIT 1")) {
            candidates.setLong(1, cohortFrom);
            candidates.setLong(2, cohortTo);
            try (ResultSet row = candidates.executeQuery()) {
                while (row.next()) {
                    LocalDate target = Instant.ofEpochMilli(row.getLong(2)).atZone(zone)
                            .toLocalDate().plusDays(days);
                    long dayStart = target.atStartOfDay(zone).toInstant().toEpochMilli();
                    long dayEnd = target.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli();
                    if (dayEnd <= start || dayStart >= end) {
                        continue;
                    }
                    cohort++;
                    rejoined.setString(1, row.getString(1));
                    rejoined.setLong(2, dayStart);
                    rejoined.setLong(3, dayEnd);
                    try (ResultSet match = rejoined.executeQuery()) {
                        if (match.next()) {
                            returned++;
                        }
                    }
                }
            }
        }
        return new AnalyticsReport.Retention(cohort, returned);
    }

    /**
     * Ended sessions that started in {@code [start, end)}; still-open sessions and recovered
     * sessions of unknown length are left out.
     */
    private List<SessionLengths.Sample> sessionSamples(long start, long end, boolean excludeStaff) throws SQLException {
        List<SessionLengths.Sample> samples = new ArrayList<>();
        if (end <= start) {
            return samples;
        }
        try (PreparedStatement select = connection.prepareStatement("""
                SELECT session.quit_ms - session.join_ms,
                       CASE WHEN player.new_player = 1 AND player.first_seen_ms = session.join_ms
                            THEN 1 ELSE 0 END
                FROM analytics_sessions session
                LEFT JOIN analytics_players player ON player.player_uuid = session.player_uuid
                WHERE session.join_ms >= ? AND session.join_ms < ? AND session.quit_ms IS NOT NULL
                  AND %s
                """.formatted(measured("session.")) + (excludeStaff ? " AND session.staff = 0" : ""))) {
            select.setLong(1, start);
            select.setLong(2, end);
            try (ResultSet row = select.executeQuery()) {
                while (row.next()) {
                    samples.add(new SessionLengths.Sample(row.getLong(1), row.getInt(2) == 1));
                }
            }
        }
        return samples;
    }

    private List<AnalyticsReport.FeatureUse> filteredFeatures(long start, long end, long previousStart, long previousEnd, int limit) throws SQLException {
        Map<String, Long> current = filteredCommands(start, end), previous = filteredCommands(previousStart, previousEnd);
        return current.entrySet().stream().sorted(Map.Entry.<String, Long>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                .limit(limit).map(e -> new AnalyticsReport.FeatureUse(e.getKey(), e.getValue(), previous.getOrDefault(e.getKey(), 0L))).toList();
    }

    private Map<String, Long> filteredCommands(long start, long end) throws SQLException {
        var totals = new HashMap<String, Long>();
        try (var q = connection.prepareStatement("SELECT action, COUNT(*) FROM analytics_actions WHERE staff = 0 AND action LIKE '%-command' AND occurred_ms >= ? AND occurred_ms < ? GROUP BY action")) {
            q.setLong(1, start); q.setLong(2, end);
            try (var rows = q.executeQuery()) {
                while (rows.next()) { String action = rows.getString(1); totals.put(action.substring(0, action.length() - 8), rows.getLong(2)); }
            }
        }
        return totals;
    }

    private AnalyticsReport.Online sampledOnline(long start, long end, boolean excludeStaff) throws SQLException {
        try (var q = connection.prepareStatement("""
                SELECT COUNT(*), AVG(active + idle), MAX(active + idle) FROM analytics_samples
                WHERE sampled_ms >= ? AND sampled_ms < ? AND staff_excluded = ?
                """)) {
            q.setLong(1, start); q.setLong(2, end); q.setInt(3, excludeStaff ? 1 : 0);
            try (var r = q.executeQuery()) {
                r.next(); long samples = r.getLong(1);
                if (samples == 0) return AnalyticsReport.Online.EMPTY;
                int peak = r.getInt(3); double average = r.getDouble(2);
                try (var hour = connection.prepareStatement("SELECT MIN(sampled_ms) FROM analytics_samples WHERE sampled_ms >= ? AND sampled_ms < ? AND staff_excluded = ? AND active + idle = ?")) {
                    hour.setLong(1, start); hour.setLong(2, end); hour.setInt(3, excludeStaff ? 1 : 0); hour.setInt(4, peak);
                    try (var row = hour.executeQuery()) { row.next(); return new AnalyticsReport.Online(peak, Instant.ofEpochMilli(hourStart(row.getLong(1))), average, samples); }
                }
            }
        }
    }

    private AnalyticsReport.Online online(long start, long end) throws SQLException {
        if (end <= start) {
            return AnalyticsReport.Online.EMPTY;
        }
        long from = hourStart(start);
        long samples;
        long sum;
        try (PreparedStatement select = connection.prepareStatement("""
                SELECT COALESCE(SUM(samples), 0), COALESCE(SUM(online_sum), 0)
                FROM analytics_online_hourly WHERE hour_start_ms >= ? AND hour_start_ms < ?
                """)) {
            select.setLong(1, from);
            select.setLong(2, end);
            try (ResultSet row = select.executeQuery()) {
                row.next();
                samples = row.getLong(1);
                sum = row.getLong(2);
            }
        }
        if (samples == 0L) {
            return AnalyticsReport.Online.EMPTY;
        }
        try (PreparedStatement select = connection.prepareStatement("""
                SELECT hour_start_ms, online_peak FROM analytics_online_hourly
                WHERE hour_start_ms >= ? AND hour_start_ms < ?
                ORDER BY online_peak DESC, hour_start_ms ASC LIMIT 1
                """)) {
            select.setLong(1, from);
            select.setLong(2, end);
            try (ResultSet row = select.executeQuery()) {
                row.next();
                return new AnalyticsReport.Online(row.getInt(2), Instant.ofEpochMilli(row.getLong(1)),
                        (double) sum / samples, samples);
            }
        }
    }

    private List<AnalyticsReport.HourPoint> chart(long start, long end) throws SQLException {
        Map<Long, Double> averages = new HashMap<>();
        long from = hourStart(start);
        try (PreparedStatement select = connection.prepareStatement("""
                SELECT hour_start_ms, samples, online_sum FROM analytics_online_hourly
                WHERE hour_start_ms >= ? AND hour_start_ms < ?
                """)) {
            select.setLong(1, from);
            select.setLong(2, end);
            try (ResultSet row = select.executeQuery()) {
                while (row.next()) {
                    averages.put(row.getLong(1), (double) row.getLong(3) / row.getLong(2));
                }
            }
        }
        List<AnalyticsReport.HourPoint> points = new ArrayList<>();
        for (long hour = from; hour < end && points.size() < 48; hour += HOUR_MILLIS) {
            points.add(new AnalyticsReport.HourPoint(Instant.ofEpochMilli(hour), averages.get(hour)));
        }
        return points;
    }

    private List<AnalyticsReport.FeatureUse> features(long start, long end, long previousStart,
                                                      long previousEnd, int limit) throws SQLException {
        Map<String, Long> current = featureTotals(start, end);
        Map<String, Long> previous = featureTotals(previousStart, previousEnd);
        return current.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed()
                        .thenComparing(Map.Entry.comparingByKey()))
                .limit(Math.max(0, limit))
                .map(entry -> new AnalyticsReport.FeatureUse(entry.getKey(), entry.getValue(),
                        previous.getOrDefault(entry.getKey(), 0L)))
                .toList();
    }

    private Map<String, Long> featureTotals(long start, long end) throws SQLException {
        Map<String, Long> totals = new LinkedHashMap<>();
        if (end <= start) {
            return totals;
        }
        try (PreparedStatement select = connection.prepareStatement("""
                SELECT feature, SUM(uses) FROM analytics_feature_hourly
                WHERE hour_start_ms >= ? AND hour_start_ms < ?
                GROUP BY feature
                """)) {
            select.setLong(1, hourStart(start));
            select.setLong(2, end);
            try (ResultSet row = select.executeQuery()) {
                while (row.next()) {
                    totals.put(row.getString(1), row.getLong(2));
                }
            }
        }
        return totals;
    }

    private Long supplyOn(LocalDate day) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(
                "SELECT supply_cents FROM analytics_money_daily WHERE day = ?")) {
            select.setString(1, day.toString());
            try (ResultSet row = select.executeQuery()) {
                return row.next() ? row.getLong(1) : null;
            }
        }
    }

    // ------------------------------------------------------------------ opening

    private StartResult open() throws SQLException, IOException, ClassNotFoundException {
        Path parent = database.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        if (Files.isSymbolicLink(database)) {
            throw new IOException("analytics.db must not be a symbolic link.");
        }
        Class.forName("org.sqlite.JDBC");
        SQLiteConfig config = new SQLiteConfig();
        config.setOpenMode(SQLiteOpenMode.READWRITE);
        config.setOpenMode(SQLiteOpenMode.CREATE);
        config.setBusyTimeout(BUSY_TIMEOUT_MILLIS);
        config.setSharedCache(false);
        config.setTransactionMode(SQLiteConfig.TransactionMode.IMMEDIATE);
        connection = DriverManager.getConnection("jdbc:sqlite:" + database, config.toProperties());
        try (Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA busy_timeout=" + BUSY_TIMEOUT_MILLIS);
            try (ResultSet mode = statement.executeQuery("PRAGMA journal_mode=WAL")) {
                if (!mode.next() || !"wal".equalsIgnoreCase(mode.getString(1))) {
                    throw new SQLException("analytics.db could not enter WAL mode.");
                }
            }
            // Statistics, not money: NORMAL is durable across crashes in WAL mode
            // and only a power cut can lose the last transactions.
            statement.execute("PRAGMA synchronous=NORMAL");
            try (ResultSet check = statement.executeQuery("PRAGMA quick_check")) {
                if (!check.next() || !"ok".equalsIgnoreCase(check.getString(1))) {
                    throw new SQLException("analytics.db failed its integrity check.");
                }
            }
        }
        int applicationId = queryInt("PRAGMA application_id");
        int version = queryInt("PRAGMA user_version");
        boolean empty = queryInt("SELECT COUNT(*) FROM sqlite_schema") == 0;
        if (applicationId != AnalyticsSchema.APPLICATION_ID && !(applicationId == 0 && empty)) {
            throw new SQLException("analytics.db belongs to another application; it is left untouched.");
        }
        if (version > AnalyticsSchema.LATEST_VERSION) {
            throw new SQLException("analytics.db has schema " + version + ", newer than this plugin ("
                    + AnalyticsSchema.LATEST_VERSION + "); it is left untouched.");
        }
        Path backup = null;
        boolean created = version == 0;
        if (version > 0 && version < AnalyticsSchema.LATEST_VERSION) {
            backup = backup(version);
        }
        migrate(version);
        verifyTables();
        long now = clock.millis();
        if (getMeta("created_at_ms") == null) {
            putMeta("created_at_ms", Long.toString(now));
        }
        collectingSinceMs = Long.parseLong(getMeta("created_at_ms"));
        if (getMeta("details_since_ms") == null) putMeta("details_since_ms", Long.toString(now));
        detailsSinceMs = Long.parseLong(getMeta("details_since_ms"));
        int recovered = recoverOpenSessions();
        // Sessions opened from now on are measured against this heartbeat if the server
        // crashes before the first minute tick.
        putMeta("heartbeat_ms", Long.toString(now));
        lastSent.clear();
        try (PreparedStatement select = connection.prepareStatement(
                "SELECT report_kind, period_key FROM analytics_reports");
             ResultSet row = select.executeQuery()) {
            while (row.next()) {
                lastSent.put(row.getString(1), row.getString(2));
            }
        }
        return new StartResult(AnalyticsSchema.LATEST_VERSION, created, recovered, backup);
    }

    private void migrate(int from) throws SQLException {
        List<List<String>> migrations = AnalyticsSchema.migrations();
        for (int version = from; version < AnalyticsSchema.LATEST_VERSION; version++) {
            int next = version + 1;
            List<String> statements = migrations.get(version);
            transaction(() -> {
                try (Statement statement = connection.createStatement()) {
                    for (String sql : statements) {
                        statement.execute(sql);
                    }
                    statement.execute("PRAGMA application_id=" + AnalyticsSchema.APPLICATION_ID);
                    statement.execute("PRAGMA user_version=" + next);
                }
                return null;
            });
        }
    }

    private void verifyTables() throws SQLException {
        for (String table : AnalyticsSchema.TABLES) {
            try (PreparedStatement select = connection.prepareStatement(
                    "SELECT COUNT(*) FROM sqlite_schema WHERE type = 'table' AND name = ?")) {
                select.setString(1, table);
                try (ResultSet row = select.executeQuery()) {
                    if (!row.next() || row.getInt(1) != 1) {
                        throw new SQLException("analytics.db is missing table " + table + ".");
                    }
                }
            }
        }
    }

    /**
     * Closes sessions left open by a crash at the last heartbeat. A session that joined at or
     * after it (or with no heartbeat at all) ends at its own join: its length is unknown and
     * {@link #MEASURED} keeps it out of the length statistics.
     */
    private int recoverOpenSessions() throws SQLException {
        String heartbeat = getMeta("heartbeat_ms");
        return transaction(() -> {
            try (PreparedStatement close = connection.prepareStatement("""
                    UPDATE analytics_sessions
                    SET quit_ms = MAX(join_ms, COALESCE(?, join_ms)), closed_by = 'RECOVERED'
                    WHERE quit_ms IS NULL
                    """)) {
                if (heartbeat == null) {
                    close.setNull(1, java.sql.Types.INTEGER);
                } else {
                    close.setLong(1, Long.parseLong(heartbeat));
                }
                return close.executeUpdate();
            }
        });
    }

    /** A verified copy before a schema upgrade, in data/analytics/backups; keeps the newest few. */
    private Path backup(int version) throws SQLException, IOException {
        Path directory = database.resolveSibling("backups");
        if (Files.isSymbolicLink(directory)) {
            throw new IOException("analytics backup directory must not be a symbolic link.");
        }
        Files.createDirectories(directory);
        Path target = directory.resolve("analytics-v" + version + "-"
                + BACKUP_STAMP.format(Instant.now(clock)) + ".db");
        if (!(connection instanceof SQLiteConnection sqlite)) {
            throw new SQLException("SQLite online backup is unavailable.");
        }
        if (sqlite.getDatabase().backup("main", target.toString(), null) != 0
                || !Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS) || Files.size(target) == 0L) {
            Files.deleteIfExists(target);
            throw new SQLException("analytics.db backup before the schema upgrade failed.");
        }
        try (var files = Files.list(directory)) {
            List<Path> backups = files
                    .filter(path -> path.getFileName().toString().matches("analytics-v\\d+-\\d{8}-\\d{6}\\.db"))
                    .sorted(Comparator.comparing((Path path) -> path.getFileName().toString()).reversed())
                    .toList();
            for (int index = BACKUPS_KEPT; index < backups.size(); index++) {
                Files.deleteIfExists(backups.get(index));
            }
        }
        return target;
    }

    // ------------------------------------------------------------------ helpers

    static long hourStart(long millis) {
        return Math.floorDiv(millis, HOUR_MILLIS) * HOUR_MILLIS;
    }

    private int delete(String sql, long before) throws SQLException {
        try (PreparedStatement delete = connection.prepareStatement(sql)) {
            delete.setLong(1, before);
            return delete.executeUpdate();
        }
    }

    private String getMeta(String key) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(
                "SELECT meta_value FROM analytics_meta WHERE meta_key = ?")) {
            select.setString(1, key);
            try (ResultSet row = select.executeQuery()) {
                return row.next() ? row.getString(1) : null;
            }
        }
    }

    private void putMeta(String key, String value) throws SQLException {
        try (PreparedStatement upsert = connection.prepareStatement("""
                INSERT INTO analytics_meta(meta_key, meta_value) VALUES (?, ?)
                ON CONFLICT(meta_key) DO UPDATE SET meta_value = excluded.meta_value
                """)) {
            upsert.setString(1, key);
            upsert.setString(2, value);
            upsert.executeUpdate();
        }
    }

    private int queryInt(String sql) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet row = statement.executeQuery(sql)) {
            return row.next() ? row.getInt(1) : 0;
        }
    }

    private <T> T transaction(SqlBlock<T> work) throws SQLException {
        boolean autoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            T result = work.run();
            connection.commit();
            return result;
        } catch (SQLException | RuntimeException failure) {
            try {
                connection.rollback();
            } catch (SQLException rollback) {
                failure.addSuppressed(rollback);
            }
            throw failure;
        } finally {
            connection.setAutoCommit(autoCommit);
        }
    }

    private void closeQuietly() {
        Connection current = connection;
        connection = null;
        if (current == null) {
            return;
        }
        try {
            current.close();
        } catch (SQLException failure) {
            logger.log(Level.WARNING, "Analytics storage did not close cleanly; SQLite recovers "
                    + "it from the WAL on the next start.", failure);
        }
    }

    /** Fire-and-forget write: false when analytics is not ready or the queue is full. */
    private boolean offer(String what, SqlWork<?> work) {
        if (state.get() != State.READY) {
            return false;
        }
        try {
            executor.execute(() -> {
                if (connection == null) {
                    return;
                }
                try {
                    work.run();
                } catch (Exception failure) {
                    warn("Analytics could not record a " + what + ": " + failure.getMessage());
                }
            });
            return true;
        } catch (RejectedExecutionException full) {
            dropped.incrementAndGet();
            warn("Analytics queue is full; a " + what + " was dropped (" + dropped.get()
                    + " dropped so far). The server is not affected.");
            return false;
        }
    }

    private <T> CompletableFuture<T> submitReady(SqlWork<T> work) {
        if (state.get() != State.READY) {
            return CompletableFuture.failedFuture(new IllegalStateException("analytics unavailable"));
        }
        return submit(() -> {
            if (connection == null) {
                throw new IllegalStateException("analytics unavailable");
            }
            return work.run();
        });
    }

    private <T> CompletableFuture<T> submit(SqlWork<T> work) {
        CompletableFuture<T> future = new CompletableFuture<>();
        try {
            executor.execute(() -> {
                try {
                    future.complete(work.run());
                } catch (Throwable failure) {
                    future.completeExceptionally(failure);
                }
            });
        } catch (RejectedExecutionException rejected) {
            future.completeExceptionally(new IllegalStateException("analytics busy", rejected));
        }
        return future;
    }

    private void warn(String message) {
        long now = System.currentTimeMillis();
        if (now - lastWarningMs < 60_000L) {
            return;
        }
        lastWarningMs = now;
        logger.warning(message);
    }

    @FunctionalInterface
    private interface SqlWork<T> {
        T run() throws Exception;
    }

    @FunctionalInterface
    private interface SqlBlock<T> {
        T run() throws SQLException;
    }
}
