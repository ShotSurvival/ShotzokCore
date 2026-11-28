package com.shotzok.challenges.persistence;

import java.io.IOException;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class ChallengeSchemaMigrator {
    private static final Pattern SCHEMA_OBJECT = Pattern.compile(
            "^CREATE\\s+(?:UNIQUE\\s+)?(TABLE|INDEX|TRIGGER)\\s+([a-z0-9_]+)\\b",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private final ChallengeBackupManager backupManager;
    private final Clock clock;

    ChallengeSchemaMigrator(ChallengeBackupManager backupManager, Clock clock) {
        this.backupManager = backupManager;
        this.clock = clock;
    }

    void migrate(Connection connection, boolean newDatabase) throws SQLException, IOException {
        int applicationId = ChallengeSql.queryInt(connection, "PRAGMA application_id");
        int currentVersion = ChallengeSql.queryInt(connection, "PRAGMA user_version");
        if (newDatabase) {
            if (applicationId != 0 || currentVersion != 0) {
                throw new SQLException(
                        "New Challenge database unexpectedly contains schema metadata.");
            }
        } else {
            if (applicationId != ChallengeSchema.APPLICATION_ID
                    || currentVersion < 1
                    || currentVersion > ChallengeSchema.LATEST_VERSION) {
                throw new SQLException(
                        "Existing Challenge database has unsupported schema metadata.");
            }
            verifySchema(connection, currentVersion);
        }
        if (currentVersion == ChallengeSchema.LATEST_VERSION) {
            return;
        }
        if (currentVersion > 0) {
            backupManager.createVerifiedBackup(connection, currentVersion);
        }
        if (currentVersion != 0 || ChallengeSchema.LATEST_VERSION != 1) {
            throw new SQLException("Challenge migration sequence contains a gap.");
        }
        applyVersionOne(connection);
        verifySchema(connection, ChallengeSchema.LATEST_VERSION);
    }

    private void applyVersionOne(Connection connection) throws SQLException {
        boolean originalAutoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        boolean committed = false;
        try {
            for (String statement : ChallengeSchema.versionOneStatements()) {
                ChallengeSql.execute(connection, statement);
            }
            try (PreparedStatement statement = connection.prepareStatement(
                    """
                    INSERT INTO challenge_schema_migrations(
                        version, name, checksum_sha256, applied_at_ms
                    ) VALUES (1, ?, ?, ?)
                    """)) {
                statement.setString(1, ChallengeSchema.MIGRATION_NAME);
                statement.setBytes(2, ChallengeSchema.checksum());
                statement.setLong(3, Math.max(0L, clock.millis()));
                ChallengeSql.requireOne(
                        statement.executeUpdate(),
                        "record Challenge schema migration");
            }
            ChallengeSql.execute(
                    connection,
                    "PRAGMA application_id = " + ChallengeSchema.APPLICATION_ID);
            ChallengeSql.execute(
                    connection,
                    "PRAGMA user_version = " + ChallengeSchema.LATEST_VERSION);
            verifySchema(connection, ChallengeSchema.LATEST_VERSION);
            connection.commit();
            committed = true;
        } finally {
            if (!committed) {
                connection.rollback();
            }
            connection.setAutoCommit(originalAutoCommit);
        }
    }

    static void verifySchema(Connection connection, int expectedVersion) throws SQLException {
        if (expectedVersion != ChallengeSchema.LATEST_VERSION
                || ChallengeSql.queryInt(connection, "PRAGMA application_id")
                != ChallengeSchema.APPLICATION_ID
                || ChallengeSql.queryInt(connection, "PRAGMA user_version")
                != expectedVersion) {
            throw new SQLException("Challenge schema identity or version is invalid.");
        }
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT name, checksum_sha256
                FROM challenge_schema_migrations
                WHERE version = 1
                """);
             ResultSet result = statement.executeQuery()) {
            if (!result.next()
                    || !ChallengeSchema.MIGRATION_NAME.equals(result.getString("name"))
                    || !MessageDigest.isEqual(
                    ChallengeSchema.checksum(),
                    result.getBytes("checksum_sha256"))
                    || result.next()) {
                throw new SQLException("Challenge schema migration history is invalid.");
            }
        }
        Map<String, SchemaObject> expected = expectedSchema();
        Map<String, SchemaObject> actual = new HashMap<>();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT name, type, sql
                FROM sqlite_schema
                WHERE sql IS NOT NULL AND name NOT LIKE 'sqlite_%'
                """);
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                String name = result.getString("name");
                if (actual.put(
                        name,
                        new SchemaObject(
                                result.getString("type"),
                                result.getString("sql"))) != null) {
                    throw new SQLException(
                            "Duplicate Challenge schema object: " + name);
                }
            }
        }
        if (!actual.keySet().equals(expected.keySet())) {
            throw new SQLException(
                    "Challenge schema object set does not match version "
                            + expectedVersion + ".");
        }
        for (Map.Entry<String, SchemaObject> entry : expected.entrySet()) {
            SchemaObject stored = actual.get(entry.getKey());
            if (!entry.getValue().type().equals(stored.type())
                    || !normalize(entry.getValue().sql())
                    .equals(normalize(stored.sql()))) {
                throw new SQLException(
                        "Challenge schema object was altered: "
                                + entry.getKey());
            }
        }
        try (PreparedStatement statement =
                     connection.prepareStatement("PRAGMA foreign_key_check");
             ResultSet result = statement.executeQuery()) {
            if (result.next()) {
                throw new SQLException("Challenge schema contains a foreign-key violation.");
            }
        }
    }

    private static Map<String, SchemaObject> expectedSchema()
            throws SQLException {
        Map<String, SchemaObject> expected = new HashMap<>();
        for (String sql : ChallengeSchema.versionOneStatements()) {
            Matcher matcher = SCHEMA_OBJECT.matcher(sql.stripLeading());
            if (!matcher.find()) {
                throw new SQLException(
                        "Challenge migration contains an unrecognized schema statement.");
            }
            String type = matcher.group(1).toLowerCase(java.util.Locale.ROOT);
            String name = matcher.group(2);
            if (expected.put(name, new SchemaObject(type, sql)) != null) {
                throw new SQLException(
                        "Challenge migration defines a duplicate schema object: "
                                + name);
            }
        }
        if (!expected.keySet().equals(ChallengeSchema.requiredObjects().keySet())) {
            throw new SQLException(
                    "Challenge schema manifest does not cover every migration object.");
        }
        return Map.copyOf(expected);
    }

    private static String normalize(String sql) {
        return sql == null ? "" : sql.replaceAll("\\s+", " ").trim();
    }

    private record SchemaObject(String type, String sql) {
    }
}
