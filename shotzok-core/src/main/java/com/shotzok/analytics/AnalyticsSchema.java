package com.shotzok.analytics;

import java.util.List;

/**
 * The versioned schema of {@code data/analytics/analytics.db}.
 *
 * <p>{@code PRAGMA application_id} marks the file as ours and
 * {@code PRAGMA user_version} holds the schema version. Each entry of
 * {@link #migrations()} upgrades from the previous version; a database from a
 * newer plugin, or a foreign SQLite file, is refused instead of modified.
 *
 * <p>Privacy: the schema has no column for IP addresses, chat or command
 * arguments. A session is a player UUID with join and quit times; commands are
 * counted per feature and hour without the player.
 */
final class AnalyticsSchema {
    /** "SANL" - ShotzokCore analytics. */
    static final int APPLICATION_ID = 0x53414E4C;
    static final int LATEST_VERSION = 3;
    static final List<String> TABLES = List.of(
            "analytics_meta",
            "analytics_players",
            "analytics_sessions",
            "analytics_online_hourly",
            "analytics_feature_hourly",
            "analytics_money_daily",
            "analytics_reports", "analytics_actions", "analytics_milestones", "analytics_samples",
            "analytics_markers", "analytics_alerts");

    private AnalyticsSchema() {
    }

    /** {@code migrations().get(n)} upgrades a database from version n to n + 1. */
    static List<List<String>> migrations() {
        return List.of(List.of(
                """
                CREATE TABLE analytics_meta (
                    meta_key TEXT PRIMARY KEY CHECK(length(meta_key) BETWEEN 1 AND 64),
                    meta_value TEXT NOT NULL CHECK(length(meta_value) <= 256)
                ) STRICT
                """,
                """
                CREATE TABLE analytics_players (
                    player_uuid TEXT PRIMARY KEY CHECK(length(player_uuid) = 36),
                    last_name TEXT NOT NULL CHECK(length(last_name) <= 64),
                    first_seen_ms INTEGER NOT NULL CHECK(first_seen_ms >= 0),
                    last_seen_ms INTEGER NOT NULL CHECK(last_seen_ms >= first_seen_ms),
                    new_player INTEGER NOT NULL CHECK(new_player IN (0, 1))
                ) STRICT
                """,
                "CREATE INDEX analytics_players_new_idx ON analytics_players(new_player, first_seen_ms)",
                "CREATE INDEX analytics_players_name_idx ON analytics_players(last_name COLLATE NOCASE)",
                """
                CREATE TABLE analytics_sessions (
                    session_id INTEGER PRIMARY KEY,
                    player_uuid TEXT NOT NULL CHECK(length(player_uuid) = 36),
                    join_ms INTEGER NOT NULL CHECK(join_ms >= 0),
                    quit_ms INTEGER CHECK(quit_ms IS NULL OR quit_ms >= join_ms),
                    closed_by TEXT CHECK(
                        (quit_ms IS NULL AND closed_by IS NULL)
                        OR (quit_ms IS NOT NULL
                            AND closed_by IN ('QUIT', 'SHUTDOWN', 'RECOVERED', 'REJOIN')))
                ) STRICT
                """,
                "CREATE INDEX analytics_sessions_join_idx ON analytics_sessions(join_ms)",
                "CREATE INDEX analytics_sessions_player_idx ON analytics_sessions(player_uuid, join_ms)",
                "CREATE INDEX analytics_sessions_open_idx ON analytics_sessions(player_uuid) WHERE quit_ms IS NULL",
                """
                CREATE TABLE analytics_online_hourly (
                    hour_start_ms INTEGER PRIMARY KEY
                        CHECK(hour_start_ms >= 0 AND hour_start_ms % 3600000 = 0),
                    samples INTEGER NOT NULL CHECK(samples > 0),
                    online_sum INTEGER NOT NULL CHECK(online_sum >= 0),
                    online_peak INTEGER NOT NULL CHECK(online_peak >= 0)
                ) STRICT
                """,
                """
                CREATE TABLE analytics_feature_hourly (
                    hour_start_ms INTEGER NOT NULL
                        CHECK(hour_start_ms >= 0 AND hour_start_ms % 3600000 = 0),
                    feature TEXT NOT NULL CHECK(length(feature) BETWEEN 1 AND 32),
                    uses INTEGER NOT NULL CHECK(uses > 0),
                    PRIMARY KEY(hour_start_ms, feature)
                ) STRICT
                """,
                """
                CREATE TABLE analytics_money_daily (
                    day TEXT PRIMARY KEY CHECK(length(day) = 10),
                    captured_at_ms INTEGER NOT NULL CHECK(captured_at_ms >= 0),
                    supply_cents INTEGER NOT NULL
                ) STRICT
                """,
                """
                CREATE TABLE analytics_reports (
                    report_kind TEXT PRIMARY KEY CHECK(report_kind IN ('daily', 'weekly')),
                    period_key TEXT NOT NULL CHECK(length(period_key) BETWEEN 1 AND 64),
                    sent_at_ms INTEGER NOT NULL CHECK(sent_at_ms >= 0)
                ) STRICT
                """), List.of(
                "ALTER TABLE analytics_players ADD COLUMN staff INTEGER NOT NULL DEFAULT 0 CHECK(staff IN (0,1))",
                "ALTER TABLE analytics_sessions ADD COLUMN staff INTEGER NOT NULL DEFAULT 0 CHECK(staff IN (0,1))",
                """
                CREATE TABLE analytics_actions (
                    event_id TEXT PRIMARY KEY CHECK(length(event_id) BETWEEN 1 AND 100),
                    player_uuid TEXT NOT NULL CHECK(length(player_uuid) = 36),
                    action TEXT NOT NULL CHECK(length(action) BETWEEN 1 AND 64),
                    occurred_ms INTEGER NOT NULL CHECK(occurred_ms >= 0),
                    staff INTEGER NOT NULL CHECK(staff IN (0,1))
                ) STRICT
                """,
                "CREATE INDEX analytics_actions_time ON analytics_actions(occurred_ms, action)",
                "CREATE INDEX analytics_actions_player ON analytics_actions(player_uuid, action, occurred_ms)",
                """
                CREATE TABLE analytics_milestones (
                    player_uuid TEXT NOT NULL CHECK(length(player_uuid) = 36),
                    action TEXT NOT NULL CHECK(length(action) BETWEEN 1 AND 64),
                    first_ms INTEGER NOT NULL CHECK(first_ms >= 0),
                    PRIMARY KEY(player_uuid, action)
                ) STRICT
                """,
                """
                CREATE TABLE analytics_samples (
                    sampled_ms INTEGER PRIMARY KEY CHECK(sampled_ms >= 0),
                    active INTEGER NOT NULL CHECK(active >= 0), idle INTEGER NOT NULL CHECK(idle >= 0),
                    staff INTEGER NOT NULL CHECK(staff >= 0), fresh INTEGER NOT NULL CHECK(fresh >= 0),
                    returning_players INTEGER NOT NULL CHECK(returning_players >= 0), mspt REAL NOT NULL CHECK(mspt >= 0),
                    lag INTEGER NOT NULL CHECK(lag IN (0,1)), exits INTEGER NOT NULL CHECK(exits >= 0),
                    lag_exits INTEGER NOT NULL CHECK(lag_exits >= 0 AND lag_exits <= exits),
                    staff_excluded INTEGER NOT NULL CHECK(staff_excluded IN (0,1))
                ) STRICT
                """,
                """
                CREATE TABLE analytics_markers (
                    marker_key TEXT PRIMARY KEY CHECK(length(marker_key) BETWEEN 1 AND 100),
                    label TEXT NOT NULL CHECK(length(label) BETWEEN 1 AND 80),
                    occurred_ms INTEGER NOT NULL CHECK(occurred_ms >= 0)
                ) STRICT
                """,
                """
                CREATE TABLE analytics_alerts (
                    alert_key TEXT PRIMARY KEY CHECK(length(alert_key) BETWEEN 1 AND 32),
                    active INTEGER NOT NULL CHECK(active IN (0,1)),
                    revision INTEGER NOT NULL CHECK(revision > 0),
                    sent_ms INTEGER NOT NULL CHECK(sent_ms >= 0)
                ) STRICT
                """), List.of(
                // Network latency per minute sample. Every column is nullable: rows sampled
                // before this version keep NULL ping_players and read as unknown, never 0 ms.
                // A tracked minute without any valid ping has ping_players = 0 and NULL values.
                "ALTER TABLE analytics_samples ADD COLUMN ping_players INTEGER CHECK(ping_players IS NULL OR ping_players >= 0)",
                "ALTER TABLE analytics_samples ADD COLUMN ping_mean REAL CHECK(ping_mean IS NULL OR ping_mean > 0)",
                "ALTER TABLE analytics_samples ADD COLUMN ping_p95 INTEGER CHECK(ping_p95 IS NULL OR ping_p95 > 0)",
                "ALTER TABLE analytics_samples ADD COLUMN ping_max INTEGER CHECK(ping_max IS NULL OR ping_max > 0)",
                "ALTER TABLE analytics_samples ADD COLUMN ping_high INTEGER CHECK(ping_high IS NULL OR ping_high >= 0)",
                "ALTER TABLE analytics_samples ADD COLUMN ping_high_ms INTEGER CHECK(ping_high_ms IS NULL OR ping_high_ms > 0)",
                "ALTER TABLE analytics_samples ADD COLUMN ping_exits INTEGER CHECK(ping_exits IS NULL OR ping_exits >= 0)"));
    }
}
