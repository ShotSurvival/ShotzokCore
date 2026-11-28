package com.shotzok.updatebook;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class UpdateBookSeenStoreTest {
    private static final Logger LOGGER = Logger.getLogger("UpdateBookSeenStoreTest");
    private static final Executor DIRECT = Runnable::run;

    @TempDir
    Path directory;

    @Test
    void seenEditionsSurviveARoundTrip() {
        Path file = directory.resolve("data").resolve("update-book-seen.yml");
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        UpdateBookSeenStore store = new UpdateBookSeenStore(file, LOGGER, DIRECT);
        store.load();

        store.markSeen(first, "2026-09-27");
        store.markSeen(second, "2026-09-20");
        store.markSeen(second, "2026-09-27");

        UpdateBookSeenStore reloaded = new UpdateBookSeenStore(file, LOGGER, DIRECT);
        reloaded.load();
        assertEquals(Optional.of("2026-09-27"), reloaded.seenEdition(first));
        assertEquals(Optional.of("2026-09-27"), reloaded.seenEdition(second));
        assertEquals(Optional.empty(), reloaded.seenEdition(UUID.randomUUID()));
        assertEquals(2, reloaded.size());
    }

    @Test
    void writesAreCoalescedAndOnlyHappenWhenSomethingChanged() throws Exception {
        Path file = directory.resolve("update-book-seen.yml");
        List<Runnable> queued = new ArrayList<>();
        UpdateBookSeenStore store = new UpdateBookSeenStore(file, LOGGER, queued::add);
        store.load();
        UUID playerId = UUID.randomUUID();

        store.markSeen(playerId, "a");
        store.markSeen(UUID.randomUUID(), "a");
        assertEquals(1, queued.size(), "one background write for a burst of changes");
        assertFalse(Files.exists(file), "nothing is written on the calling thread");

        queued.removeFirst().run();
        byte[] written = Files.readAllBytes(file);
        assertTrue(new String(written, StandardCharsets.UTF_8).contains(playerId.toString()));

        store.markSeen(playerId, "a");
        assertTrue(queued.isEmpty(), "re-marking the same edition schedules nothing");
        store.flush();
        assertArrayEquals(written, Files.readAllBytes(file));
    }

    @Test
    void aMissingFileStartsEmptyAndFlushCreatesTheDirectory() {
        Path file = directory.resolve("nested").resolve("data").resolve("seen.yml");
        UpdateBookSeenStore store = new UpdateBookSeenStore(file, LOGGER, DIRECT);
        store.load();
        assertEquals(0, store.size());

        store.markSeen(UUID.randomUUID(), "e1");

        assertTrue(Files.isRegularFile(file));
    }

    @Test
    void anUnreadableFileIsNeverOverwritten() throws Exception {
        Path file = directory.resolve("update-book-seen.yml");
        byte[] broken = "seen:\n  a: [unclosed\n".getBytes(StandardCharsets.UTF_8);
        Files.write(file, broken);
        UpdateBookSeenStore store = new UpdateBookSeenStore(file, LOGGER, DIRECT);
        store.load();
        UUID playerId = UUID.randomUUID();

        store.markSeen(playerId, "e1");
        store.flush();

        assertEquals(Optional.of("e1"), store.seenEdition(playerId), "still works in memory");
        assertArrayEquals(broken, Files.readAllBytes(file));
    }

    @Test
    void invalidEntriesAreIgnoredOnLoad() throws Exception {
        Path file = directory.resolve("update-book-seen.yml");
        UUID valid = UUID.randomUUID();
        Files.writeString(file, "seen:\n"
                + "  not-a-uuid: \"e1\"\n"
                + "  " + valid + ": \"e2\"\n"
                + "  " + UUID.randomUUID() + ": \"\"\n");
        UpdateBookSeenStore store = new UpdateBookSeenStore(file, LOGGER, DIRECT);

        store.load();

        assertEquals(1, store.size());
        assertEquals(Optional.of("e2"), store.seenEdition(valid));
    }

    @Test
    void aRejectingSchedulerStillLeavesTheChangeForTheShutdownFlush() {
        Path file = directory.resolve("update-book-seen.yml");
        UpdateBookSeenStore store = new UpdateBookSeenStore(file, LOGGER, task -> {
            throw new IllegalStateException("plugin disabled");
        });
        store.load();
        UUID playerId = UUID.randomUUID();

        store.markSeen(playerId, "e1");
        assertFalse(Files.exists(file));
        store.flush();

        UpdateBookSeenStore reloaded = new UpdateBookSeenStore(file, LOGGER, DIRECT);
        reloaded.load();
        assertEquals(Optional.of("e1"), reloaded.seenEdition(playerId));
    }
}
