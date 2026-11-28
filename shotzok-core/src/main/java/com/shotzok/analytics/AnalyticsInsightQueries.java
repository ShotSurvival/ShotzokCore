package com.shotzok.analytics;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Queries are owned by AnalyticsStore's single worker, never by the game thread. */
final class AnalyticsInsightQueries {
    private AnalyticsInsightQueries() { }

    static AnalyticsInsights read(Connection db, AnalyticsPeriod period, Instant now, Instant since,
            Instant details, long dropped, int retentionDays, boolean excludeStaff) throws SQLException {
        long from = period.start().toInstant().toEpochMilli();
        long to = Math.min(period.end().toInstant().toEpochMilli(), now.toEpochMilli());
        String filter = excludeStaff ? " AND staff = 0" : "";
        AnalyticsInsights.Population population;
        try (var q = db.prepareStatement("""
                SELECT COUNT(*), COALESCE(SUM(active),0), COALESCE(SUM(idle),0), COALESCE(SUM(staff),0),
                    COALESCE(SUM(fresh),0), COALESCE(SUM(returning_players),0), AVG(mspt), COALESCE(SUM(lag),0),
                    COALESCE(SUM(exits),0), COALESCE(SUM(lag_exits),0)
                FROM analytics_samples WHERE sampled_ms >= ? AND sampled_ms < ? AND staff_excluded = ?
                """)) {
            window(q, from, to);
            q.setInt(3, excludeStaff ? 1 : 0);
            try (var r = q.executeQuery()) {
                r.next(); population = new AnalyticsInsights.Population(r.getLong(1), r.getLong(2), r.getLong(3),
                        r.getLong(4), r.getLong(5), r.getLong(6), r.getLong(1) == 0 ? Double.NaN : r.getDouble(7),
                        r.getLong(8), r.getLong(9), r.getLong(10));
            }
        }
        var actions = new ArrayList<AnalyticsInsights.Action>();
        try (var q = db.prepareStatement("""
                SELECT action, SUM(uses), COUNT(*), SUM(CASE WHEN uses > 1 THEN 1 ELSE 0 END)
                FROM (SELECT action, player_uuid, COUNT(*) AS uses FROM analytics_actions
                      WHERE occurred_ms >= ? AND occurred_ms < ? %s GROUP BY action, player_uuid)
                GROUP BY action ORDER BY SUM(uses) DESC, action LIMIT 40
                """.formatted(filter))) {
            window(q, from, to);
            try (var r = q.executeQuery()) {
                while (r.next()) actions.add(new AnalyticsInsights.Action(r.getString(1), r.getLong(2), r.getInt(3), r.getInt(4)));
            }
        }
        List<AnalyticsInsights.Milestone> milestones = milestones(db, Math.max(from, details.toEpochMilli()), to, filter);
        List<AnalyticsInsights.Cohort> cohorts = cohorts(db, to, now.toEpochMilli(), retentionDays, period.zone(), filter);
        List<AnalyticsInsights.Marker> markers = markers(db, from, to, now.toEpochMilli(), retentionDays, details.toEpochMilli(), filter);
        long previousFrom = period.previousStart().toInstant().toEpochMilli();
        long previousTo = Math.min(period.previousEnd().toInstant().toEpochMilli(), now.toEpochMilli());
        return new AnalyticsInsights(since, details, dropped, population, actions, milestones, cohorts, markers, null, null,
                ping(db, from, to, excludeStaff), ping(db, previousFrom, previousTo, excludeStaff));
    }

    /** Ping facts from minute samples; rows from before ping collection (NULL ping_players) are unknown. */
    static AnalyticsInsights.Ping ping(Connection db, long from, long to, boolean excludeStaff) throws SQLException {
        if (from >= to) return AnalyticsInsights.Ping.UNKNOWN;
        try (var q = db.prepareStatement("""
                SELECT COUNT(ping_players), COALESCE(SUM(CASE WHEN ping_players > 0 THEN 1 ELSE 0 END), 0),
                    SUM(ping_mean * ping_players) / SUM(CASE WHEN ping_players > 0 THEN ping_players END),
                    AVG(ping_p95), MAX(ping_p95),
                    COALESCE(SUM(CASE WHEN ping_players > 0 AND ping_p95 >= ping_high_ms THEN 1 ELSE 0 END), 0),
                    COALESCE(SUM(CASE WHEN ping_players IS NOT NULL THEN exits END), 0), COALESCE(SUM(ping_exits), 0)
                FROM analytics_samples WHERE sampled_ms >= ? AND sampled_ms < ? AND staff_excluded = ?
                """)) {
            window(q, from, to);
            q.setInt(3, excludeStaff ? 1 : 0);
            try (var r = q.executeQuery()) {
                r.next();
                long tracked = r.getLong(1);
                if (tracked == 0) return AnalyticsInsights.Ping.UNKNOWN;
                return new AnalyticsInsights.Ping(tracked, r.getLong(2), nullable(r, 3), nullable(r, 4), nullable(r, 5),
                        r.getLong(6), r.getLong(7), r.getLong(8));
            }
        }
    }

    private static double nullable(java.sql.ResultSet r, int column) throws SQLException {
        double value = r.getDouble(column);
        return r.wasNull() ? Double.NaN : value;
    }

    private static List<AnalyticsInsights.Milestone> milestones(Connection db, long from, long to, String filter) throws SQLException {
        var results = new ArrayList<AnalyticsInsights.Milestone>();
        long day = 86_400_000L;
        // Only players with a full 24-hour observation window enter the denominator.
        for (String action : List.of("rtp-completed", "sell-completed", "home-saved")) {
            int eligible = 0;
            var durations = new ArrayList<Long>();
            try (var q = db.prepareStatement("""
                    SELECT p.first_seen_ms, m.first_ms FROM analytics_players p
                    LEFT JOIN analytics_milestones m ON m.player_uuid = p.player_uuid AND m.action = ?
                    WHERE p.new_player = 1 AND p.first_seen_ms >= ? AND p.first_seen_ms <= ?
                    %s ORDER BY m.first_ms - p.first_seen_ms
                    """.formatted(filter))) {
                q.setString(1, action); q.setLong(2, from); q.setLong(3, to - day);
                try (var r = q.executeQuery()) {
                    while (r.next()) {
                        eligible++;
                        long achieved = r.getLong(2);
                        if (!r.wasNull() && achieved >= r.getLong(1) && achieved < r.getLong(1) + day)
                            durations.add(achieved - r.getLong(1));
                    }
                }
            }
            int n = durations.size();
            long median = n == 0 ? -1 : durations.get((n - 1) / 2) / 2 + durations.get(n / 2) / 2
                    + (durations.get((n - 1) / 2) % 2 + durations.get(n / 2) % 2) / 2;
            results.add(new AnalyticsInsights.Milestone(action, n, eligible, median));
        }
        return results;
    }

    private static List<AnalyticsInsights.Cohort> cohorts(Connection db, long end, long now, int kept,
            ZoneId zone, String filter) throws SQLException {
        LocalDate last = Instant.ofEpochMilli(Math.max(0, end - 1)).atZone(zone).toLocalDate();
        long earliest = Math.max(now - kept * 86_400_000L, last.minusWeeks(7)
                .with(TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY)).atStartOfDay(zone).toInstant().toEpochMilli());
        Map<LocalDate, int[]> weeks = new LinkedHashMap<>();
        try (var q = db.prepareStatement("SELECT player_uuid, first_seen_ms FROM analytics_players WHERE new_player = 1 AND first_seen_ms >= ? AND first_seen_ms < ?" + filter + " ORDER BY first_seen_ms DESC");
             var returned = db.prepareStatement("SELECT 1 FROM analytics_sessions WHERE player_uuid = ? AND join_ms >= ? AND join_ms < ?" + filter + " LIMIT 1")) {
            window(q, earliest, end);
            try (var r = q.executeQuery()) {
                while (r.next()) {
                    LocalDate joined = Instant.ofEpochMilli(r.getLong(2)).atZone(zone).toLocalDate();
                    int[] counts = weeks.computeIfAbsent(joined.with(TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY)), key -> new int[7]);
                    counts[0]++;
                    int index = 1;
                    for (int days : List.of(1, 7, 30)) {
                        long start = joined.plusDays(days).atStartOfDay(zone).toInstant().toEpochMilli();
                        long stop = joined.plusDays(days + 1).atStartOfDay(zone).toInstant().toEpochMilli();
                        if (stop <= end) {
                            counts[index]++;
                            returned.setString(1, r.getString(1)); returned.setLong(2, start); returned.setLong(3, stop);
                            try (var match = returned.executeQuery()) { if (match.next()) counts[index + 1]++; }
                        }
                        index += 2;
                    }
                }
            }
        }
        return weeks.entrySet().stream().map(e -> {
            int[] n = e.getValue();
            return new AnalyticsInsights.Cohort(e.getKey().toString(), n[0], new AnalyticsReport.Retention(n[1], n[2]),
                    new AnalyticsReport.Retention(n[3], n[4]), new AnalyticsReport.Retention(n[5], n[6]));
        }).toList();
    }

    private static List<AnalyticsInsights.Marker> markers(Connection db, long from, long to, long now,
            int kept, long detailsSince, String filter) throws SQLException {
        var markers = new ArrayList<AnalyticsInsights.Marker>();
        try (var q = db.prepareStatement("SELECT label, occurred_ms FROM analytics_markers WHERE occurred_ms >= ? AND occurred_ms < ? ORDER BY occurred_ms DESC LIMIT 5")) {
            window(q, from, to);
            try (var r = q.executeQuery()) {
                while (r.next()) {
                    long at = r.getLong(2), span = Math.min(7 * 86_400_000L, Math.max(0, to - at));
                    // Do not invent pre-release history after retention pruning.
                    span = Math.min(span, Math.max(0, at - Math.max(detailsSince, now - kept * 86_400_000L)));
                    markers.add(new AnalyticsInsights.Marker(r.getString(1), Instant.ofEpochMilli(at),
                            (int) count(db, "SELECT COUNT(DISTINCT player_uuid) FROM analytics_sessions WHERE join_ms < ?2 AND COALESCE(quit_ms, ?2) > ?1" + filter, at - span, at),
                            (int) count(db, "SELECT COUNT(DISTINCT player_uuid) FROM analytics_sessions WHERE join_ms < ?2 AND COALESCE(quit_ms, ?2) > ?1" + filter, at, at + span),
                            count(db, "SELECT COUNT(*) FROM analytics_actions WHERE occurred_ms >= ? AND occurred_ms < ? AND action NOT LIKE '%-command' AND action NOT LIKE '%-opened'" + filter, at - span, at),
                            count(db, "SELECT COUNT(*) FROM analytics_actions WHERE occurred_ms >= ? AND occurred_ms < ? AND action NOT LIKE '%-command' AND action NOT LIKE '%-opened'" + filter, at, at + span), span));
                }
            }
        }
        return markers;
    }

    private static long count(Connection db, String sql, long from, long to) throws SQLException {
        if (from >= to) return 0;
        try (var q = db.prepareStatement(sql)) {
            window(q, from, to); try (var r = q.executeQuery()) { return r.next() ? r.getLong(1) : 0; }
        }
    }
    private static void window(PreparedStatement q, long from, long to) throws SQLException { q.setLong(1, from); q.setLong(2, to); }
}
