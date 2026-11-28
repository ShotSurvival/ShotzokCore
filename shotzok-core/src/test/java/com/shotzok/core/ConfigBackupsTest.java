package com.shotzok.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConfigBackupsTest {
    private static final Clock FIXED_CLOCK = Clock.fixed(
            Instant.parse("2026-08-01T12:34:56Z"),
            ZoneOffset.UTC);

    @TempDir
    Path temporaryFolder;

    @Test
    void requiredBackupReturnsVerifiedExactCopy() throws Exception {
        Path source = temporaryFolder.resolve("settings.yml");
        byte[] contents = "enabled: true\n".getBytes(StandardCharsets.UTF_8);
        Files.write(source, contents);

        Path backup = ConfigBackups.backupRequired(
                source,
                temporaryFolder.resolve("backups"),
                FIXED_CLOCK);

        assertEquals("20260801-123456-settings.yml", backup.getFileName().toString());
        assertArrayEquals(contents, Files.readAllBytes(backup));
        assertArrayEquals(contents, Files.readAllBytes(source));
    }

    @Test
    void repeatedRequiredBackupsNeverOverwriteEarlierCopy() throws Exception {
        Path source = temporaryFolder.resolve("settings.yml");
        Files.writeString(source, "enabled: true\n", StandardCharsets.UTF_8);
        Path directory = temporaryFolder.resolve("backups");

        Path first = ConfigBackups.backupRequired(source, directory, FIXED_CLOCK);
        Files.writeString(source, "enabled: false\n", StandardCharsets.UTF_8);
        Path second = ConfigBackups.backupRequired(source, directory, FIXED_CLOCK);

        assertEquals("20260801-123456-settings.yml", first.getFileName().toString());
        assertEquals("20260801-123456-2-settings.yml", second.getFileName().toString());
        assertEquals("enabled: true\n", Files.readString(first));
        assertEquals("enabled: false\n", Files.readString(second));
    }

    @Test
    void requiredBackupFailsClosedForMissingSource() {
        Path directory = temporaryFolder.resolve("backups");

        assertThrows(IOException.class, () -> ConfigBackups.backupRequired(
                temporaryFolder.resolve("missing.yml"),
                directory,
                FIXED_CLOCK));
        assertFalse(Files.exists(directory));
    }

    @Test
    void requiredBackupFailsClosedWhenBackupPathIsAFile() throws Exception {
        Path source = temporaryFolder.resolve("settings.yml");
        Files.writeString(source, "enabled: true\n");
        Path invalidDirectory = temporaryFolder.resolve("backups");
        Files.writeString(invalidDirectory, "not a directory");

        assertThrows(IOException.class, () -> ConfigBackups.backupRequired(
                source,
                invalidDirectory,
                FIXED_CLOCK));
        assertEquals("enabled: true\n", Files.readString(source));
    }

    @Test
    void legacyBestEffortApiAndProductionCallsCannotReturn() throws Exception {
        assertTrue(Arrays.stream(ConfigBackups.class.getDeclaredMethods())
                .noneMatch(method -> method.getName().equals("backup")));
        Path production = Path.of("src", "main", "java");
        assertTrue(Files.isDirectory(production));
        try (var files = Files.walk(production)) {
            assertTrue(files
                    .filter(path -> path.toString().endsWith(".java"))
                    .noneMatch(path -> containsLegacyCall(path)));
        }
    }

    private static boolean containsLegacyCall(Path source) {
        try {
            return Files.readString(source).contains("ConfigBackups.backup(");
        } catch (IOException exception) {
            throw new java.io.UncheckedIOException(exception);
        }
    }
}
