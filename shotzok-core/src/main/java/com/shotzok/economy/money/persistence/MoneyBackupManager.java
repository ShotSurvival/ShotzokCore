package com.shotzok.economy.money.persistence;

import com.shotzok.economy.money.MoneyIntegrityReport;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteConnection;
import org.sqlite.SQLiteOpenMode;

final class MoneyBackupManager {
    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter
            .ofPattern("yyyyMMdd-HHmmss")
            .withZone(ZoneOffset.UTC);

    private final Path directory;
    private final int retentionCount;
    private final Clock clock;

    MoneyBackupManager(Path directory, int retentionCount, Clock clock) {
        this.directory = directory.toAbsolutePath().normalize();
        this.retentionCount = retentionCount;
        this.clock = clock;
    }

    Path createVerifiedBackup(
            Connection connection,
            int sourceVersion,
            List<MoneySchemaMigration> migrations
    ) throws SQLException, IOException {
        prepareDirectory();
        Path backup = availablePath(sourceVersion);
        if (!(connection instanceof SQLiteConnection sqliteConnection)) {
            throw new SQLException("SQLite online backup API is unavailable.");
        }
        int result = sqliteConnection.getDatabase().backup("main", backup.toString(), null);
        if (result != 0) {
            throw new SQLException("SQLite online backup failed with result code " + result + ".");
        }
        verify(backup, sourceVersion, migrations);
        rotateVerifiedBackups(backup);
        if (Files.isSymbolicLink(backup)
                || !Files.isRegularFile(backup, LinkOption.NOFOLLOW_LINKS)
                || Files.size(backup) == 0L) {
            throw new IOException("The newly verified Money backup disappeared during retention rotation.");
        }
        return backup;
    }

    private void prepareDirectory() throws IOException {
        if (Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.isSymbolicLink(directory) || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Money backup path is not a safe directory.");
            }
            return;
        }
        Files.createDirectories(directory);
        if (Files.isSymbolicLink(directory)) {
            throw new IOException("Money backup directory cannot be a symbolic link.");
        }
    }

    private Path availablePath(int sourceVersion) {
        String base = TIMESTAMP.format(Instant.now(clock)) + "-v" + sourceVersion + "-money";
        Path candidate = directory.resolve(base + ".db");
        int duplicate = 2;
        while (Files.exists(candidate, LinkOption.NOFOLLOW_LINKS)) {
            candidate = directory.resolve(base + "-" + duplicate + ".db");
            duplicate++;
        }
        return candidate;
    }

    private void verify(
            Path backup,
            int sourceVersion,
            List<MoneySchemaMigration> migrations
    ) throws SQLException, IOException {
        try {
            if (Files.isSymbolicLink(backup)
                    || !Files.isRegularFile(backup, LinkOption.NOFOLLOW_LINKS)
                    || Files.size(backup) == 0L) {
                throw new IOException("Money backup is missing or unsafe.");
            }

            SQLiteConfig config = new SQLiteConfig();
            config.setReadOnly(true);
            config.setOpenMode(SQLiteOpenMode.READONLY);
            config.enforceForeignKeys(true);
            try (Connection verification =
                         DriverManager.getConnection("jdbc:sqlite:" + backup, config.toProperties())) {
                String integrity = MoneySql.queryString(verification, "PRAGMA integrity_check");
                if (!"ok".equalsIgnoreCase(integrity)) {
                    throw new SQLException("Money backup failed SQLite integrity verification.");
                }
                if (MoneySql.queryInt(verification, "PRAGMA application_id")
                        != MoneySchema.APPLICATION_ID) {
                    throw new SQLException("Money backup has an unexpected application ID.");
                }
                if (MoneySql.queryInt(verification, "PRAGMA user_version") != sourceVersion) {
                    throw new SQLException("Money backup has an unexpected schema version.");
                }
                MoneySchemaMigrator.verifyMigrationHistory(
                        verification,
                        migrations,
                        sourceVersion);
                MoneySchemaValidator.validate(verification, migrations, sourceVersion);
                MoneyIntegrityReport ledgerIntegrity = new MoneyIntegrityChecker(
                        verification,
                        new MoneyPayloadCodec(),
                        clock).check("STARTUP");
                if (!ledgerIntegrity.healthy()) {
                    // Carry the violations so an operator can act on the failure instead of
                    // only learning that something was wrong.
                    throw new SQLException("Money backup failed ledger reconciliation: "
                            + String.join("; ", ledgerIntegrity.violations()));
                }
                if (sourceVersion >= 3) {
                    com.shotzok.economy.auction.AuctionIntegrityReport auctionIntegrity =
                            new AuctionSqlStore(verification, clock).integrityReport();
                    if (!auctionIntegrity.healthy()) {
                        throw new SQLException(
                                "Money backup failed Auction reconciliation: "
                                        + String.join("; ", auctionIntegrity.violations()));
                    }
                }
            }
        } catch (SQLException | IOException exception) {
            try {
                Files.deleteIfExists(backup);
            } catch (IOException deletionFailure) {
                exception.addSuppressed(deletionFailure);
            }
            throw exception;
        }
    }

    private void rotateVerifiedBackups(Path protectedBackup) throws IOException {
        Path protectedPath = protectedBackup.toAbsolutePath().normalize();
        if (!protectedPath.getParent().equals(directory)) {
            throw new IOException("Refusing to protect a Money backup outside the configured directory.");
        }
        List<Path> backups;
        try (var paths = Files.list(directory)) {
            backups = paths
                    .filter(path -> path.getFileName().toString().endsWith("-money.db")
                            || path.getFileName().toString().matches(".+-money-\\d+\\.db"))
                    .filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                    .sorted(Comparator
                            .comparing((Path path) ->
                                    !path.toAbsolutePath().normalize().equals(protectedPath))
                            .thenComparing(
                                    path -> path.getFileName().toString(),
                                    Comparator.reverseOrder()))
                    .toList();
        }
        for (int index = retentionCount; index < backups.size(); index++) {
            Path candidate = backups.get(index).toAbsolutePath().normalize();
            if (!candidate.getParent().equals(directory)) {
                throw new IOException("Refusing to rotate a Money backup outside the configured directory.");
            }
            Files.delete(candidate);
        }
    }
}
