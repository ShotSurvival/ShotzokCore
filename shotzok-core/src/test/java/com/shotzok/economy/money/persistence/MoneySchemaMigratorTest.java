package com.shotzok.economy.money.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.economy.money.MoneyServiceState;
import com.shotzok.economy.money.MoneySystemAccount;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(30)
class MoneySchemaMigratorTest {
    private static final String PHASE_ONE_V1_CHECKSUM =
            "498ac0e9bdfec304e1ee4e829c938512f5ecc0d53255b1300995479deb4466ef";

    @TempDir
    Path temporaryDirectory;

    @Test
    void initialMigrationRecordsVersionApplicationIdAndChecksum() throws Exception {
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory)) {
            var startup = fixture.start();
            assertEquals(MoneyServiceState.READY, startup.state(), startup::toString);
            assertEquals(MoneySchema.LATEST_VERSION, fixture.queryLong("PRAGMA user_version"));
            assertEquals(MoneySchema.APPLICATION_ID, fixture.queryLong("PRAGMA application_id"));
            assertEquals(
                    MoneySchema.LATEST_VERSION,
                    fixture.queryLong("SELECT COUNT(*) FROM money_schema_migrations"));
            assertEquals(32L, fixture.queryLong(
                    "SELECT length(checksum_sha256) FROM money_schema_migrations WHERE version = 1"));
            assertEquals((long) MoneySystemAccount.values().length, fixture.queryLong(
                    "SELECT COUNT(*) FROM money_accounts WHERE kind = 'SYSTEM'"));
            assertTrue(fixture.queryLong(
                    "SELECT COUNT(*) FROM sqlite_schema WHERE type = 'trigger' AND name LIKE 'money_%'") >= 18L);
        }
    }

    @Test
    void phaseOneMigrationChecksumIsImmutableAcrossAdditiveUpgrades() {
        assertEquals(
                PHASE_ONE_V1_CHECKSUM,
                HexFormat.of().formatHex(
                        MoneySchemaMigrator.checksum(
                                MoneySchema.migrations().getFirst())));
    }

    @Test
    void phaseTwoDatabaseUpgradesTransactionallyToAuctionSchema() throws Exception {
        Path database = temporaryDirectory
                .resolve("phase2-to-auction")
                .resolve("money.db");
        Path backups = temporaryDirectory.resolve("phase2-to-auction-backups");
        Files.createDirectories(database.getParent());
        Class.forName("org.sqlite.JDBC");
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database)) {
            List<MoneySchemaMigration> phaseTwo =
                    MoneySchema.migrations().subList(0, 2);
            MoneyBackupManager manager =
                    new MoneyBackupManager(backups, 3, MoneyTestFixture.CLOCK);
            new MoneySchemaMigrator(
                    phaseTwo,
                    manager,
                    MoneyTestFixture.CLOCK).migrate(connection, true);
            assertEquals(2, queryInt(connection, "PRAGMA user_version"));
            assertEquals(expectedSystemAccounts(2), queryInt(
                    connection,
                    "SELECT COUNT(*) FROM money_accounts WHERE kind='SYSTEM'"));

            new MoneySchemaMigrator(
                    MoneySchema.migrations(),
                    manager,
                    MoneyTestFixture.CLOCK).migrate(connection, false);

            assertEquals(MoneySchema.LATEST_VERSION,
                    queryInt(connection, "PRAGMA user_version"));
            // An upgrade seeds exactly the system accounts introduced after version 2 and
            // preserves every account that already existed.
            assertEquals(expectedSystemAccounts(MoneySchema.LATEST_VERSION), queryInt(
                    connection,
                    "SELECT COUNT(*) FROM money_accounts WHERE kind='SYSTEM'"));
            assertEquals(6, queryInt(
                    connection,
                    "SELECT COUNT(*) FROM sqlite_schema "
                            + "WHERE type='table' AND name LIKE 'auction_%'"));
            MoneySchemaValidator.validate(
                    connection,
                    MoneySchema.migrations(),
                    MoneySchema.LATEST_VERSION);
        }
    }

    @Test
    void schemaAndChecksumRemainStableAcrossNonLatinFormatLocales()
            throws Exception {
        Locale original = Locale.getDefault(Locale.Category.FORMAT);
        Path databaseRoot = temporaryDirectory.resolve("locale stable schema");
        try {
            Locale.setDefault(Locale.Category.FORMAT, Locale.forLanguageTag("ar-EG"));
            try (MoneyTestFixture writer = MoneyTestFixture.ready(databaseRoot)) {
                assertEquals(MoneyServiceState.READY, writer.start().state());
            }

            Locale.setDefault(Locale.Category.FORMAT, Locale.forLanguageTag("fa-IR"));
            try (MoneyTestFixture reader = MoneyTestFixture.ready(databaseRoot)) {
                assertEquals(MoneyServiceState.READY, reader.start().state());
                assertEquals(
                        MoneySchema.LATEST_VERSION,
                        reader.queryLong("SELECT COUNT(*) FROM money_schema_migrations"));
            }
        } finally {
            Locale.setDefault(Locale.Category.FORMAT, original);
        }
    }

    @Test
    void failingMigrationRollsBackEveryStatementAndSchemaMarker() throws Exception {
        Path database = temporaryDirectory
                .resolve("migration failure with spaces")
                .resolve("money.db");
        Files.createDirectories(database.getParent());
        Class.forName("org.sqlite.JDBC");

        MoneySchemaMigration broken = new MoneySchemaMigration(
                1,
                "deliberately-broken",
                false,
                List.of(
                        """
                        CREATE TABLE money_schema_migrations (
                            version INTEGER PRIMARY KEY,
                            name TEXT NOT NULL,
                            checksum_sha256 BLOB NOT NULL,
                            applied_at_ms INTEGER NOT NULL
                        )
                        """,
                        "CREATE TABLE migration_partial_marker(value INTEGER NOT NULL)",
                        "CREATE TABLE this statement is not valid SQL"));
        MoneyBackupManager backups = new MoneyBackupManager(
                temporaryDirectory.resolve("migration backups"),
                2,
                MoneyTestFixture.CLOCK);

        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database)) {
            MoneySchemaMigrator migrator = new MoneySchemaMigrator(
                    List.of(broken),
                    backups,
                    MoneyTestFixture.CLOCK);

            assertThrows(SQLException.class, () -> migrator.migrate(connection, true));
            assertEquals(0, queryInt(connection, "PRAGMA application_id"));
            assertEquals(0, queryInt(connection, "PRAGMA user_version"));
            assertEquals(0, queryInt(
                    connection,
                    """
                    SELECT COUNT(*)
                    FROM sqlite_schema
                    WHERE name IN ('money_schema_migrations', 'migration_partial_marker')
                    """));
        }
    }

    @Test
    void checksumMismatchAndNewerSchemaBothFailClosedWithoutDowngrade() throws Exception {
        Path checksumCase = temporaryDirectory.resolve("checksum");
        MoneyTestFixture checksumWriter = MoneyTestFixture.ready(checksumCase);
        try {
            checksumWriter.start();
            checksumWriter.shutdown();
            checksumWriter.executeSql("DROP TRIGGER money_schema_migrations_immutable_update");
            checksumWriter.executeSql(
                    "UPDATE money_schema_migrations SET checksum_sha256 = zeroblob(32) WHERE version = 1");

            try (MoneyTestFixture reader = MoneyTestFixture.ready(checksumCase)) {
                assertEquals(MoneyServiceState.FAILED, reader.start().state());
                assertEquals(MoneySchema.LATEST_VERSION, reader.queryLong("PRAGMA user_version"));
                assertEquals(0L, reader.queryLong(
                        """
                        SELECT COUNT(*)
                        FROM money_schema_migrations
                        WHERE version = 1 AND checksum_sha256 <> zeroblob(32)
                        """));
            }
        } finally {
            checksumWriter.close();
        }

        Path newerCase = temporaryDirectory.resolve("newer");
        MoneyTestFixture newerWriter = MoneyTestFixture.ready(newerCase);
        try {
            newerWriter.start();
            newerWriter.shutdown();
            newerWriter.executeSql("PRAGMA user_version = " + (MoneySchema.LATEST_VERSION + 1));

            try (MoneyTestFixture reader = MoneyTestFixture.ready(newerCase)) {
                assertEquals(MoneyServiceState.FAILED, reader.start().state());
                assertEquals(
                        MoneySchema.LATEST_VERSION + 1L,
                        reader.queryLong("PRAGMA user_version"));
            }
        } finally {
            newerWriter.close();
        }
    }

    @Test
    void destructiveMigrationRequiresAWorkingVerifiedBackupBeforeAnySchemaChange()
            throws Exception {
        MoneySchemaMigration first = MoneySchema.migrations().getFirst();
        String destructiveStatement =
                "CREATE TABLE destructive_step_marker(value INTEGER NOT NULL)";
        List<String> destructiveTarget = java.util.stream.Stream.concat(
                first.statements().stream(),
                java.util.stream.Stream.of(destructiveStatement))
                .toList();
        MoneySchemaMigration destructive = new MoneySchemaMigration(
                2,
                "destructive-test-step",
                true,
                List.of(destructiveStatement),
                destructiveTarget);

        Path successDatabase = temporaryDirectory
                .resolve("verified backup success")
                .resolve("money.db");
        Path successBackups = temporaryDirectory.resolve("verified backups");
        Files.createDirectories(successDatabase.getParent());
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + successDatabase)) {
            new MoneySchemaMigrator(
                    List.of(first),
                    new MoneyBackupManager(successBackups, 2, MoneyTestFixture.CLOCK),
                    MoneyTestFixture.CLOCK)
                    .migrate(connection, true);
            new MoneySchemaMigrator(
                    List.of(first, destructive),
                    new MoneyBackupManager(successBackups, 2, MoneyTestFixture.CLOCK),
                    MoneyTestFixture.CLOCK)
                    .migrate(connection, false);
            assertEquals(2, queryInt(connection, "PRAGMA user_version"));
            assertEquals(1, queryInt(
                    connection,
                    "SELECT COUNT(*) FROM sqlite_schema WHERE name = 'destructive_step_marker'"));
        }
        try (var backups = Files.list(successBackups)) {
            assertEquals(1L, backups.filter(Files::isRegularFile).count());
        }

        Path failureDatabase = temporaryDirectory
                .resolve("verified backup failure")
                .resolve("money.db");
        Path unsafeBackupPath = temporaryDirectory.resolve("backup-path-is-a-file");
        Files.createDirectories(failureDatabase.getParent());
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + failureDatabase)) {
            new MoneySchemaMigrator(
                    List.of(first),
                    new MoneyBackupManager(
                            temporaryDirectory.resolve("unused backups"),
                            2,
                            MoneyTestFixture.CLOCK),
                    MoneyTestFixture.CLOCK)
                    .migrate(connection, true);
        }
        Files.writeString(unsafeBackupPath, "blocks backup directory creation");
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + failureDatabase)) {
            MoneySchemaMigrator migrator = new MoneySchemaMigrator(
                    List.of(first, destructive),
                    new MoneyBackupManager(unsafeBackupPath, 2, MoneyTestFixture.CLOCK),
                    MoneyTestFixture.CLOCK);

            assertThrows(java.io.IOException.class, () -> migrator.migrate(connection, false));
            assertEquals(1, queryInt(connection, "PRAGMA user_version"));
            assertEquals(0, queryInt(
                    connection,
                    "SELECT COUNT(*) FROM sqlite_schema WHERE name = 'destructive_step_marker'"));
        }
    }

    @Test
    void destructiveMigrationRequiresManifestAndValidatesItBeforeCommit()
            throws Exception {
        MoneySchemaMigration first = MoneySchema.migrations().getFirst();
        assertThrows(IllegalArgumentException.class, () -> new MoneySchemaMigration(
                2,
                "missing-target-manifest",
                true,
                List.of("DROP INDEX money_transactions_type_idx")));

        MoneySchemaMigration invalidTarget = new MoneySchemaMigration(
                2,
                "invalid-target-manifest",
                true,
                List.of("DROP INDEX money_transactions_type_idx"),
                first.statements());
        Path database = temporaryDirectory
                .resolve("invalid target is transactional")
                .resolve("money.db");
        Files.createDirectories(database.getParent());

        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database)) {
            new MoneySchemaMigrator(
                    List.of(first),
                    new MoneyBackupManager(
                            temporaryDirectory.resolve("invalid target bootstrap backups"),
                            2,
                            MoneyTestFixture.CLOCK),
                    MoneyTestFixture.CLOCK)
                    .migrate(connection, true);

            MoneySchemaMigrator migrator = new MoneySchemaMigrator(
                    List.of(first, invalidTarget),
                    new MoneyBackupManager(
                            temporaryDirectory.resolve("invalid target migration backups"),
                            2,
                            MoneyTestFixture.CLOCK),
                    MoneyTestFixture.CLOCK);
            assertThrows(SQLException.class, () -> migrator.migrate(connection, false));

            assertEquals(1, queryInt(connection, "PRAGMA user_version"));
            assertEquals(1, queryInt(
                    connection,
                    "SELECT COUNT(*) FROM sqlite_schema "
                            + "WHERE type = 'index' AND name = 'money_transactions_type_idx'"));
            assertEquals(1, queryInt(
                    connection,
                    "SELECT COUNT(*) FROM money_schema_migrations"));
        }
    }

    @Test
    void everyExistingDatabaseUpgradeRequiresBackupEvenIfMarkedNonDestructive()
            throws Exception {
        MoneySchemaMigration first = MoneySchema.migrations().getFirst();
        MoneySchemaMigration mislabeledUpgrade = new MoneySchemaMigration(
                2,
                "mislabeled-nondestructive-upgrade",
                false,
                List.of("CREATE TABLE mislabeled_upgrade(value INTEGER NOT NULL)"));
        Path database = temporaryDirectory
                .resolve("all upgrades require backup")
                .resolve("money.db");
        Path unusableBackupPath =
                temporaryDirectory.resolve("all upgrades backup path is a file");
        Files.createDirectories(database.getParent());
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database)) {
            new MoneySchemaMigrator(
                    List.of(first),
                    new MoneyBackupManager(
                            temporaryDirectory.resolve("all upgrades bootstrap"),
                            2,
                            MoneyTestFixture.CLOCK),
                    MoneyTestFixture.CLOCK)
                    .migrate(connection, true);
        }
        Files.writeString(unusableBackupPath, "not a directory");

        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database)) {
            MoneySchemaMigrator migrator = new MoneySchemaMigrator(
                    List.of(first, mislabeledUpgrade),
                    new MoneyBackupManager(
                            unusableBackupPath,
                            2,
                            MoneyTestFixture.CLOCK),
                    MoneyTestFixture.CLOCK);
            assertThrows(java.io.IOException.class, () -> migrator.migrate(connection, false));
            assertEquals(1, queryInt(connection, "PRAGMA user_version"));
            assertEquals(1, queryInt(connection, "SELECT COUNT(*) FROM money_schema_migrations"));
            assertEquals(0, queryInt(
                    connection,
                    "SELECT COUNT(*) FROM sqlite_schema WHERE name = 'mislabeled_upgrade'"));
        }
    }

    @Test
    void backupRotationAlwaysRetainsTheNewlyVerifiedBackupAcrossClockRollback()
            throws Exception {
        Path databaseRoot = temporaryDirectory.resolve("clock rollback database");
        Path backupDirectory = temporaryDirectory.resolve("clock rollback backups");
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(databaseRoot)) {
            assertEquals(MoneyServiceState.READY, fixture.start().state());
            fixture.shutdown();

            Files.createDirectories(backupDirectory);
            Path futureDatedBackup =
                    backupDirectory.resolve("20991231-235959-v1-money.db");
            Files.writeString(futureDatedBackup, "older retained file with a future timestamp");

            Path created;
            try (Connection connection =
                         DriverManager.getConnection("jdbc:sqlite:" + fixture.databasePath())) {
                created = new MoneyBackupManager(
                        backupDirectory,
                        1,
                        MoneyTestFixture.CLOCK)
                        .createVerifiedBackup(
                                connection,
                                MoneySchema.LATEST_VERSION,
                                MoneySchema.migrations());
            }

            assertTrue(Files.isRegularFile(created));
            assertTrue(Files.size(created) > 0L);
            assertTrue(Files.notExists(futureDatedBackup));
            try (var backups = Files.list(backupDirectory)) {
                assertEquals(1L, backups
                        .filter(Files::isRegularFile)
                        .filter(path -> path.getFileName().toString().endsWith("-money.db")
                                || path.getFileName().toString().matches(".+-money-\\d+\\.db"))
                        .count());
            }
        }
    }

    @Test
    void destructiveRecreateUsesAnExplicitTargetSchemaManifest() throws Exception {
        MoneySchemaMigration first = MoneySchema.migrations().getFirst();
        String originalIndex =
                "CREATE INDEX money_transactions_type_idx ON money_transactions(operation_type, decided_at_ms DESC)";
        String replacementIndex =
                "CREATE INDEX money_transactions_type_idx ON money_transactions(reason_code, decided_at_ms DESC)";
        List<String> targetSchema = first.statements().stream()
                .map(statement -> statement.equals(originalIndex) ? replacementIndex : statement)
                .toList();
        MoneySchemaMigration second = new MoneySchemaMigration(
                2,
                "replace-type-index",
                true,
                List.of(
                        "DROP INDEX money_transactions_type_idx",
                        replacementIndex),
                targetSchema);
        Path database = temporaryDirectory.resolve("target manifest").resolve("money.db");
        Files.createDirectories(database.getParent());

        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database)) {
            new MoneySchemaMigrator(
                    List.of(first, second),
                    new MoneyBackupManager(
                            temporaryDirectory.resolve("target manifest backups"),
                            2,
                            MoneyTestFixture.CLOCK),
                    MoneyTestFixture.CLOCK)
                    .migrate(connection, true);

            assertEquals(2, queryInt(connection, "PRAGMA user_version"));
            MoneySchemaValidator.validate(connection, List.of(first, second), 2);
        }
    }

    /** The number of system accounts a database at {@code schemaVersion} must hold. */
    private static int expectedSystemAccounts(int schemaVersion) {
        return (int) java.util.Arrays.stream(MoneySystemAccount.values())
                .filter(account -> account.expectedAt(schemaVersion))
                .count();
    }

    private int queryInt(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(sql)) {
            if (!result.next()) {
                throw new SQLException("Query returned no row.");
            }
            return result.getInt(1);
        }
    }
}
