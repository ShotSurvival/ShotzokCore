package com.shotzok.core;

import java.io.File;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Objects;

public final class ConfigBackups {
    private static final DateTimeFormatter FORMATTER = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private ConfigBackups() {
    }

    /**
     * Creates and validates a config backup or throws before a caller may
     * continue with a destructive rewrite.
     */
    public static synchronized Path backupRequired(
            ShotzokCorePlugin plugin,
            File file
    ) throws IOException {
        Objects.requireNonNull(plugin, "plugin");
        Objects.requireNonNull(file, "file");
        Path folder = plugin.getDataFolder().toPath()
                .resolve("backups")
                .resolve("configs");
        return backupRequired(file.toPath(), folder, Clock.systemDefaultZone());
    }

    /**
     * Filesystem-only variant used by isolated migration code and tests.
     */
    public static synchronized Path backupRequired(
            Path source,
            Path backupDirectory
    ) throws IOException {
        return backupRequired(source, backupDirectory, Clock.systemDefaultZone());
    }

    static synchronized Path backupRequired(
            Path source,
            Path backupDirectory,
            Clock clock
    ) throws IOException {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(backupDirectory, "backupDirectory");
        Objects.requireNonNull(clock, "clock");

        Path normalizedSource = source.toAbsolutePath().normalize();
        if (Files.isSymbolicLink(normalizedSource)
                || !Files.isRegularFile(normalizedSource, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Config backup source must be a regular non-symbolic file: "
                    + normalizedSource);
        }

        Path normalizedDirectory = backupDirectory.toAbsolutePath().normalize();
        if (Files.exists(normalizedDirectory, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.isSymbolicLink(normalizedDirectory)
                    || !Files.isDirectory(normalizedDirectory, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Config backup path is not a regular directory: "
                        + normalizedDirectory);
            }
        } else {
            Files.createDirectories(normalizedDirectory);
            if (Files.isSymbolicLink(normalizedDirectory)
                    || !Files.isDirectory(normalizedDirectory, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Could not create a safe config backup directory: "
                        + normalizedDirectory);
            }
        }

        String timestamp = LocalDateTime.now(clock).format(FORMATTER);
        while (true) {
            Path backup = availableName(
                    normalizedDirectory.toFile(),
                    timestamp,
                    normalizedSource.getFileName().toString()).toPath();
            try {
                Files.copy(normalizedSource, backup, StandardCopyOption.COPY_ATTRIBUTES);
            } catch (FileAlreadyExistsException collision) {
                continue;
            } catch (IOException exception) {
                deleteIncompleteBackup(backup, exception);
                throw exception;
            }

            try {
                if (Files.mismatch(normalizedSource, backup) != -1L) {
                    throw new IOException("Config backup verification failed for "
                            + normalizedSource.getFileName());
                }
                try (FileChannel channel = FileChannel.open(backup, StandardOpenOption.WRITE)) {
                    channel.force(true);
                }
                return backup;
            } catch (IOException exception) {
                deleteIncompleteBackup(backup, exception);
                throw exception;
            }
        }
    }

    private static void deleteIncompleteBackup(Path backup, IOException failure) {
        try {
            Files.deleteIfExists(backup);
        } catch (IOException cleanupFailure) {
            failure.addSuppressed(cleanupFailure);
        }
    }

    static File availableName(File folder, String timestamp, String fileName) {
        File backup = new File(folder, timestamp + "-" + fileName);
        int duplicate = 2;
        while (backup.exists()) {
            backup = new File(folder, timestamp + "-" + duplicate + "-" + fileName);
            duplicate++;
        }
        return backup;
    }
}
