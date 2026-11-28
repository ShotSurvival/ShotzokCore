package com.shotzok.challenges;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ChallengeDataFileWriterTest {
    @TempDir
    Path temporaryFolder;

    @Test
    void retriesTransientWindowsReplaceAndCleansItsUniqueTemporaryFile() throws Exception {
        JavaPlugin plugin = mock(JavaPlugin.class);
        when(plugin.getLogger()).thenReturn(Logger.getLogger("ChallengeDataFileWriterTest"));
        AtomicInteger moves = new AtomicInteger();
        AtomicInteger sleeps = new AtomicInteger();
        ChallengeDataFileWriter writer = new ChallengeDataFileWriter(
                plugin,
                temporaryFolder,
                (source, target, options) -> {
                    if (moves.incrementAndGet() <= 2) {
                        throw new AccessDeniedException(
                                source.toString(),
                                target.toString(),
                                "simulated transient Windows file lock");
                    }
                    return Files.move(source, target, options);
                },
                ignored -> sleeps.incrementAndGet());
        UUID uuid = UUID.randomUUID();

        assertTrue(writer.write(uuid, "progress:\n  mining_stone: 64\n"));

        assertEquals("progress:\n  mining_stone: 64\n", Files.readString(
                temporaryFolder.resolve(uuid + ".yml")));
        assertEquals(3, moves.get());
        assertEquals(1, sleeps.get());
        try (var files = Files.list(temporaryFolder)) {
            assertFalse(files.anyMatch(path -> path.getFileName().toString().endsWith(".tmp")));
        }
    }

    @Test
    void permanentReplaceFailureKeepsThePreviousCompleteSnapshot() throws Exception {
        JavaPlugin plugin = mock(JavaPlugin.class);
        when(plugin.getLogger()).thenReturn(Logger.getLogger("ChallengeDataFileWriterTest"));
        UUID uuid = UUID.randomUUID();
        Path target = temporaryFolder.resolve(uuid + ".yml");
        Files.writeString(target, "progress:\n  mining_stone: 17\n");
        ChallengeDataFileWriter writer = new ChallengeDataFileWriter(
                plugin,
                temporaryFolder,
                (source, destination, options) -> {
                    throw new AccessDeniedException(
                            source.toString(),
                            destination.toString(),
                            "simulated permanent Windows file lock");
                },
                ignored -> {
                });

        assertFalse(writer.write(uuid, "progress:\n  mining_stone: 18\n"));

        assertEquals("progress:\n  mining_stone: 17\n", Files.readString(target));
        try (var files = Files.list(temporaryFolder)) {
            assertFalse(files.anyMatch(path -> path.getFileName().toString().endsWith(".tmp")));
        }
    }
}
