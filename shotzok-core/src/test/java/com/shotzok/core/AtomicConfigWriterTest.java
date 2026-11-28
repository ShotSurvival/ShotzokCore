package com.shotzok.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.CopyOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AtomicConfigWriterTest {
    @TempDir
    Path temporaryFolder;

    @Test
    void writesNewCompleteConfigWithoutLeavingTemporaryFiles() throws Exception {
        Path target = temporaryFolder.resolve("settings.yml");

        AtomicConfigWriter.writeUtf8(target, "enabled: true\n");

        assertEquals("enabled: true\n", Files.readString(target));
        assertOnlyTargetRemains(target);
    }

    @Test
    void replacesExistingConfigCompletely() throws Exception {
        Path target = temporaryFolder.resolve("settings.yml");
        Files.writeString(target, "old: true\n");
        byte[] replacement = "new: true\n".getBytes(StandardCharsets.UTF_8);

        AtomicConfigWriter.write(target, replacement);

        assertArrayEquals(replacement, Files.readAllBytes(target));
        assertOnlyTargetRemains(target);
    }

    @Test
    void nonAtomicFallbackStillReplacesExistingTarget() throws Exception {
        Path target = temporaryFolder.resolve("settings.yml");
        Files.writeString(target, "old: true\n");
        AtomicInteger attempts = new AtomicInteger();

        AtomicConfigWriter.write(
                target,
                "new: true\n".getBytes(StandardCharsets.UTF_8),
                (source, destination, options) -> {
                    attempts.incrementAndGet();
                    if (contains(options, StandardCopyOption.ATOMIC_MOVE)) {
                        throw new AtomicMoveNotSupportedException(
                                source.toString(), destination.toString(), "fixture");
                    }
                    Files.move(source, destination, options);
                });

        assertEquals(2, attempts.get());
        assertEquals("new: true\n", Files.readString(target));
        assertOnlyTargetRemains(target);
    }

    @Test
    void failedFallbackLeavesOriginalTargetAndCleansTemporaryFile() throws Exception {
        Path target = temporaryFolder.resolve("settings.yml");
        Files.writeString(target, "old: true\n");

        assertThrows(IOException.class, () -> AtomicConfigWriter.write(
                target,
                "new: true\n".getBytes(StandardCharsets.UTF_8),
                (source, destination, options) -> {
                    if (contains(options, StandardCopyOption.ATOMIC_MOVE)) {
                        throw new AtomicMoveNotSupportedException(
                                source.toString(), destination.toString(), "fixture");
                    }
                    throw new IOException("forced fallback failure");
                }));

        assertEquals("old: true\n", Files.readString(target));
        assertOnlyTargetRemains(target);
    }

    @Test
    void refusesDirectoryAsConfigTarget() throws Exception {
        Path target = temporaryFolder.resolve("settings.yml");
        Files.createDirectory(target);

        assertThrows(IOException.class, () -> AtomicConfigWriter.writeUtf8(
                target, "enabled: true\n"));
    }

    private static boolean contains(CopyOption[] options, CopyOption expected) {
        return Arrays.asList(options).contains(expected);
    }

    private void assertOnlyTargetRemains(Path target) throws Exception {
        try (var files = Files.list(temporaryFolder)) {
            assertEquals(
                    java.util.List.of(target.toAbsolutePath().normalize()),
                    files.map(path -> path.toAbsolutePath().normalize()).toList());
        }
    }
}
