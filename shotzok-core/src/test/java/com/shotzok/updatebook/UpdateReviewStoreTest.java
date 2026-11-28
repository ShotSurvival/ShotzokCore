package com.shotzok.updatebook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class UpdateReviewStoreTest {
    @TempDir
    Path directory;

    @Test
    void reviewsSurviveARestartWithEveryField() throws Exception {
        UpdateReviewStore store = store();
        UUID player = UUID.randomUUID();
        UpdateReview review = review("UR-20260927-AAAAAA", player, "2026-09-27", 4,
                "Line one\n**not bold** @everyone", Instant.parse("2026-09-27T10:00:00Z"));
        store.append(review).get();

        UpdateReviewStore reloaded = store();
        reloaded.load();
        assertEquals(List.of(review), reloaded.newestFirst());
        assertEquals(1, reloaded.count(player, "2026-09-27"));
        assertEquals(0, reloaded.count(player, "2026-10-01"));
        assertEquals(0, reloaded.count(UUID.randomUUID(), "2026-09-27"));
    }

    @Test
    void deliveredMarkerIsDurableAndRemovesTheReviewFromTheQueue() throws Exception {
        UpdateReviewStore store = store();
        UpdateReview older = review("UR-20260927-000001", UUID.randomUUID(), "e", 0, "first",
                Instant.parse("2026-09-27T10:00:00Z"));
        UpdateReview newer = review("UR-20260927-000002", UUID.randomUUID(), "e", 5, "second",
                Instant.parse("2026-09-27T11:00:00Z"));
        store.append(newer).get();
        store.append(older).get();
        assertEquals(List.of("UR-20260927-000001", "UR-20260927-000002"),
                store.undelivered(10).stream().map(UpdateReview::id).toList());
        assertEquals(1, store.undelivered(1).size());

        assertTrue(store.markDelivered(older.id(), "123456789012345678"));
        assertEquals(List.of(newer), store.undelivered(10));

        UpdateReviewStore reloaded = store();
        reloaded.load();
        assertEquals(List.of(newer), reloaded.undelivered(10));
        UpdateReview marked = reloaded.newestFirst().getLast();
        assertTrue(marked.delivered());
        assertEquals("123456789012345678", marked.discordMessageId());
        assertFalse(reloaded.markDelivered("UR-unknown", "1"));
    }

    @Test
    void aFailedWriteCachesNothing() {
        UpdateReviewStore store = new UpdateReviewStore(directory, Logger.getAnonymousLogger(),
                task -> {
                    throw new RejectedExecutionException("shutting down");
                });
        assertThrows(ExecutionException.class, () -> store.append(review("UR-20260927-BBBBBB",
                UUID.randomUUID(), "e", 3, "text here", Instant.now())).get());
        assertTrue(store.newestFirst().isEmpty());
    }

    @Test
    void anExistingIdIsNeverOverwritten() throws Exception {
        UpdateReviewStore store = store();
        UpdateReview first = review("UR-20260927-CCCCCC", UUID.randomUUID(), "e", 3, "one review",
                Instant.now());
        store.append(first).get();
        assertThrows(ExecutionException.class, () -> store.append(review(first.id(),
                UUID.randomUUID(), "e", 1, "other", Instant.now())).get());
        assertEquals(List.of(first), store.newestFirst());
    }

    @Test
    void unreadableFilesAreSkippedAndLeftAlone() throws Exception {
        Files.createDirectories(directory);
        Path broken = directory.resolve("UR-20260927-DDDDDD.yml");
        Files.writeString(broken, "id: [unterminated");
        UpdateReviewStore store = store();
        store.load();
        assertTrue(store.newestFirst().isEmpty());
        assertEquals("id: [unterminated", Files.readString(broken));
    }

    @Test
    void idsAreReadableAndUnique() {
        Instant now = Instant.parse("2026-09-27T10:00:00Z");
        String id = UpdateReviewStore.newId(now, UUID.fromString("3fa2c1aa-0000-0000-0000-000000000000"));
        assertEquals("UR-20260927-3FA2C1", id);
    }

    private UpdateReviewStore store() {
        return new UpdateReviewStore(directory, Logger.getAnonymousLogger(), Runnable::run);
    }

    static UpdateReview review(String id, UUID player, String edition, int rating, String text,
                               Instant at) {
        return new UpdateReview(id, player, "Steve", edition, rating, text, at, false, "");
    }
}
