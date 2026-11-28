package com.shotzok.economy.money.persistence;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.util.Arrays;
import java.util.List;

final class MoneySchemaMigrator {
    private final List<MoneySchemaMigration> migrations;
    private final MoneyBackupManager backupManager;
    private final Clock clock;
    private final MoneyCommitGate commitGate;

    MoneySchemaMigrator(
            List<MoneySchemaMigration> migrations,
            MoneyBackupManager backupManager,
            Clock clock
    ) {
        this(migrations, backupManager, clock, new MoneyCommitGate());
    }

    MoneySchemaMigrator(
            List<MoneySchemaMigration> migrations,
            MoneyBackupManager backupManager,
            Clock clock,
            MoneyCommitGate commitGate
    ) {
        this.migrations = List.copyOf(migrations);
        this.backupManager = backupManager;
        this.clock = clock;
        this.commitGate = commitGate;
    }

    void migrate(Connection connection, boolean newDatabase) throws SQLException, IOException {
        verifyMigrationSequence();
        int applicationId = MoneySql.queryInt(connection, "PRAGMA application_id");
        int currentVersion = MoneySql.queryInt(connection, "PRAGMA user_version");

        if (newDatabase) {
            if (applicationId != 0 || currentVersion != 0) {
                throw new SQLException("New Money database unexpectedly contains schema metadata.");
            }
        } else {
            if (applicationId != MoneySchema.APPLICATION_ID) {
                throw new SQLException("Existing Money database has an unknown or missing application ID.");
            }
            if (currentVersion < 1) {
                throw new SQLException("Existing Money database is missing its schema version.");
            }
        }
        if (currentVersion > latestVersion()) {
            throw new SQLException("Money database was created by a newer unsupported schema version.");
        }
        if (!newDatabase) {
            verifyMigrationHistory(connection, migrations, currentVersion);
            MoneySchemaValidator.validate(connection, migrations, currentVersion);
        }

        for (MoneySchemaMigration migration : migrations) {
            if (migration.version() <= currentVersion) {
                continue;
            }
            if (migration.version() != currentVersion + 1) {
                throw new SQLException("Money schema migration history contains a gap.");
            }
            if (!newDatabase) {
                backupManager.createVerifiedBackup(
                        connection,
                        currentVersion,
                        migrations);
            }
            apply(connection, migration);
            currentVersion = migration.version();
        }

        if (MoneySql.queryInt(connection, "PRAGMA application_id") != MoneySchema.APPLICATION_ID
                || MoneySql.queryInt(connection, "PRAGMA user_version") != latestVersion()) {
            throw new SQLException("Money schema metadata did not persist correctly.");
        }
        for (MoneySchemaMigration migration : migrations) {
            if (migration.version() <= currentVersion) {
                verifyAppliedMigration(connection, migration);
            }
        }
        verifyMigrationHistory(connection, migrations, currentVersion);
        MoneySchemaValidator.validate(connection, migrations, currentVersion);
    }

    private void apply(Connection connection, MoneySchemaMigration migration) throws SQLException {
        boolean originalAutoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        boolean committed = false;
        try {
            for (String sql : migration.statements()) {
                MoneySql.execute(connection, sql);
            }
            try (PreparedStatement statement = connection.prepareStatement(
                    """
                    INSERT INTO money_schema_migrations(version, name, checksum_sha256, applied_at_ms)
                    VALUES (?, ?, ?, ?)
                    """)) {
                statement.setInt(1, migration.version());
                statement.setString(2, migration.name());
                statement.setBytes(3, checksum(migration));
                statement.setLong(4, clock.millis());
                if (statement.executeUpdate() != 1) {
                    throw new SQLException("Could not record Money schema migration.");
                }
            }
            MoneySql.execute(connection, "PRAGMA application_id = " + MoneySchema.APPLICATION_ID);
            MoneySql.execute(connection, "PRAGMA user_version = " + migration.version());
            verifyMigrationHistory(connection, migrations, migration.version());
            MoneySchemaValidator.validate(connection, migrations, migration.version());
            if (!commitGate.runIfOpen(connection::commit)) {
                throw new SQLException("Money migration commit was cancelled by shutdown.");
            }
            committed = true;
        } finally {
            if (!committed) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    throw new SQLException("Money migration failed and rollback also failed.", rollbackFailure);
                }
            }
            connection.setAutoCommit(originalAutoCommit);
        }
    }

    static void verifyMigrationHistory(
            Connection connection,
            List<MoneySchemaMigration> migrations,
            int currentVersion
    ) throws SQLException {
        int rowCount;
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT COUNT(*) FROM money_schema_migrations");
             ResultSet result = statement.executeQuery()) {
            if (!result.next()) {
                throw new SQLException("Money schema migration history returned no count.");
            }
            rowCount = result.getInt(1);
        }
        if (rowCount != currentVersion) {
            throw new SQLException("Money schema migration history contains extra or missing rows.");
        }
        for (MoneySchemaMigration migration : migrations) {
            if (migration.version() <= currentVersion) {
                verifyAppliedMigration(connection, migration);
            }
        }
    }

    private static void verifyAppliedMigration(
            Connection connection,
            MoneySchemaMigration migration
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT name, checksum_sha256
                FROM money_schema_migrations
                WHERE version = ?
                """)) {
            statement.setInt(1, migration.version());
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    throw new SQLException("Money schema migration history is incomplete at version "
                            + migration.version() + ".");
                }
                if (!migration.name().equals(result.getString("name"))
                        || !Arrays.equals(checksum(migration), result.getBytes("checksum_sha256"))) {
                    throw new SQLException("Money schema migration checksum mismatch at version "
                            + migration.version() + ".");
                }
                if (result.next()) {
                    throw new SQLException("Duplicate Money schema migration history.");
                }
            }
        }
    }

    private void verifyMigrationSequence() {
        int expected = 1;
        for (MoneySchemaMigration migration : migrations) {
            if (migration.version() != expected) {
                throw new IllegalStateException("Money schema migration list is not contiguous.");
            }
            expected++;
        }
    }

    private int latestVersion() {
        return migrations.isEmpty() ? 0 : migrations.getLast().version();
    }

    static byte[] checksum(MoneySchemaMigration migration) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (DataOutputStream output = new DataOutputStream(bytes)) {
                write(output, String.valueOf(migration.version()));
                write(output, migration.name());
                for (String statement : migration.statements()) {
                    write(output, statement);
                }
                if (!migration.targetSchemaStatements().isEmpty()) {
                    write(output, "__target_schema_manifest__");
                    for (String statement : migration.targetSchemaStatements()) {
                        write(output, statement);
                    }
                }
            }
            return digest.digest(bytes.toByteArray());
        } catch (NoSuchAlgorithmException | IOException exception) {
            throw new IllegalStateException("Could not checksum Money schema migration.", exception);
        }
    }

    private static void write(DataOutputStream output, String value) throws IOException {
        byte[] encoded = value.getBytes(StandardCharsets.UTF_8);
        output.writeInt(encoded.length);
        output.write(encoded);
    }
}
