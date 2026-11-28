package com.shotzok.challenges.persistence;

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

final class ChallengeBackupManager {
    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter
            .ofPattern("yyyyMMdd-HHmmss")
            .withZone(ZoneOffset.UTC);

    private final Path backupDirectory;
    private final int retentionCount;
    private final Clock clock;

    ChallengeBackupManager(Path backupDirectory, int retentionCount, Clock clock) {
        this.backupDirectory = backupDirectory.toAbsolutePath().normalize();
        this.retentionCount = retentionCount;
        this.clock = clock;
    }

    Path createVerifiedBackup(Connection source, int sourceVersion)
            throws SQLException, IOException {
        prepareDirectory();
        Path backup = availablePath(sourceVersion);
        if (!(source instanceof SQLiteConnection sqlite)) {
            throw new SQLException("Challenge SQLite online backup API is unavailable.");
        }
        int result = sqlite.getDatabase().backup("main", backup.toString(), null);
        if (result != 0) {
            throw new SQLException(
                    "Challenge SQLite online backup failed with result code " + result + ".");
        }
        verify(backup, sourceVersion);
        rotate(backup);
        return backup;
    }

    private void prepareDirectory() throws IOException {
        if (Files.exists(backupDirectory, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.isSymbolicLink(backupDirectory)
                    || !Files.isDirectory(backupDirectory, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Challenge backup path is unsafe.");
            }
            return;
        }
        Files.createDirectories(backupDirectory);
        if (Files.isSymbolicLink(backupDirectory)) {
            throw new IOException("Challenge backup directory cannot be a symbolic link.");
        }
    }

    private Path availablePath(int sourceVersion) {
        String base = TIMESTAMP.format(Instant.now(clock))
                + "-v" + sourceVersion + "-sell-challenges";
        Path candidate = backupDirectory.resolve(base + ".db");
        int duplicate = 2;
        while (Files.exists(candidate, LinkOption.NOFOLLOW_LINKS)) {
            candidate = backupDirectory.resolve(base + "-" + duplicate + ".db");
            duplicate++;
        }
        return candidate;
    }

    private void verify(Path backup, int sourceVersion) throws SQLException, IOException {
        try {
            if (Files.isSymbolicLink(backup)
                    || !Files.isRegularFile(backup, LinkOption.NOFOLLOW_LINKS)
                    || Files.size(backup) == 0L) {
                throw new IOException("Challenge backup is missing or unsafe.");
            }
            SQLiteConfig config = new SQLiteConfig();
            config.setReadOnly(true);
            config.setOpenMode(SQLiteOpenMode.READONLY);
            config.enforceForeignKeys(true);
            try (Connection verification = DriverManager.getConnection(
                    "jdbc:sqlite:" + backup,
                    config.toProperties())) {
                if (!"ok".equalsIgnoreCase(
                        ChallengeSql.queryString(verification, "PRAGMA integrity_check"))
                        || ChallengeSql.queryInt(verification, "PRAGMA application_id")
                        != ChallengeSchema.APPLICATION_ID
                        || ChallengeSql.queryInt(verification, "PRAGMA user_version")
                        != sourceVersion) {
                    throw new SQLException("Challenge backup failed verification.");
                }
                ChallengeSchemaMigrator.verifySchema(verification, sourceVersion);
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

    private void rotate(Path protectedBackup) throws IOException {
        Path protectedPath = protectedBackup.toAbsolutePath().normalize();
        if (!protectedPath.getParent().equals(backupDirectory)) {
            throw new IOException("Challenge backup escaped its configured directory.");
        }
        List<Path> backups;
        try (var stream = Files.list(backupDirectory)) {
            backups = stream
                    .filter(path -> path.getFileName().toString()
                            .matches(".+-sell-challenges(?:-\\d+)?\\.db"))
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
            if (!candidate.getParent().equals(backupDirectory)) {
                throw new IOException("Refusing to rotate an external Challenge backup.");
            }
            Files.delete(candidate);
        }
    }
}
