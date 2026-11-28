package com.shotzok.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RtpCooldownRepositoryTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void preparedCooldownPersistsAcrossRestartAndFailsClosed() throws Exception {
        Path database = temporaryDirectory.resolve("cooldowns.db");
        UUID player = UUID.randomUUID();
        UUID operation = UUID.randomUUID();
        long now = 10_000L;
        RtpCooldownRepository first = repository(database);
        first.open(now).join();

        assertTrue(first.prepare(player, operation, now + 60_000L, now).join());
        assertEquals(60_000L, first.remainingMillis(player, now));
        first.close().join();
        assertTrue(first.awaitClosed(Duration.ofSeconds(5)));

        RtpCooldownRepository restarted = repository(database);
        restarted.open(now + 1_000L).join();

        assertEquals(59_000L, restarted.remainingMillis(player, now + 1_000L));
        assertTrue(restarted.commit(player, operation, now + 1_000L).join());
        restarted.close().join();
        assertTrue(restarted.awaitClosed(Duration.ofSeconds(5)));
    }

    @Test
    void abortAndExpiryCleanupDoNotConsumeCooldown() throws Exception {
        Path database = temporaryDirectory.resolve("cooldowns.db");
        RtpCooldownRepository repository = repository(database);
        repository.open(1_000L).join();
        UUID player = UUID.randomUUID();
        UUID operation = UUID.randomUUID();

        repository.prepare(player, operation, 2_000L, 1_000L).join();
        assertTrue(repository.abort(player, operation).join());
        assertEquals(0L, repository.remainingMillis(player, 1_001L));
        repository.prepare(player, UUID.randomUUID(), 2_000L, 1_000L).join();
        assertEquals(1, repository.cleanup(2_000L).join());
        assertEquals(0L, repository.remainingMillis(player, 2_000L));
        repository.close().join();
        assertTrue(repository.awaitClosed(Duration.ofSeconds(5)));
    }

    @Test
    void databaseUsesWalStrictSchemaAndRejectsCorruption() throws Exception {
        Path database = temporaryDirectory.resolve("cooldowns.db");
        RtpCooldownRepository repository = repository(database);
        repository.open(1_000L).join();
        try (var connection = DriverManager.getConnection("jdbc:sqlite:" + database);
                var statement = connection.createStatement()) {
            try (var result = statement.executeQuery("PRAGMA journal_mode")) {
                assertTrue(result.next());
                assertEquals("wal", result.getString(1).toLowerCase(java.util.Locale.ROOT));
            }
            try (var result = statement.executeQuery("""
                    SELECT strict FROM pragma_table_list
                    WHERE name = 'rtp_cooldowns'
                    """)) {
                assertTrue(result.next());
                assertEquals(1, result.getInt(1));
            }
        }
        repository.close().join();
        assertTrue(repository.awaitClosed(Duration.ofSeconds(5)));

        Path corrupt = temporaryDirectory.resolve("corrupt.db");
        Files.writeString(corrupt, "not sqlite");
        RtpCooldownRepository broken = repository(corrupt);
        assertThrows(CompletionException.class, () -> broken.open(1_000L).join());
        assertEquals(RtpCooldownRepository.State.FAILED, broken.state());
        assertFalse(broken.ready());
        broken.close().join();
        assertTrue(broken.awaitClosed(Duration.ofSeconds(5)));
    }

    @Test
    void conflictingCommitCannotAcknowledgeAnotherOperation() throws Exception {
        RtpCooldownRepository repository =
                repository(temporaryDirectory.resolve("cooldowns.db"));
        repository.open(1_000L).join();
        UUID player = UUID.randomUUID();
        repository.prepare(player, UUID.randomUUID(), 10_000L, 1_000L).join();

        assertThrows(
                CompletionException.class,
                () -> repository.commit(player, UUID.randomUUID(), 1_100L).join());
        assertEquals(8_900L, repository.remainingMillis(player, 1_100L));
        repository.close().join();
        assertTrue(repository.awaitClosed(Duration.ofSeconds(5)));
    }

    @Test
    void acceptedAbortDrainsWhenClosingBegins() throws Exception {
        RtpCooldownRepository repository =
                repository(temporaryDirectory.resolve("cooldowns.db"));
        repository.open(1_000L).join();
        UUID player = UUID.randomUUID();
        UUID operation = UUID.randomUUID();
        repository.prepare(player, operation, 10_000L, 1_000L).join();

        var abort = repository.abort(player, operation);
        var close = repository.close();

        assertTrue(abort.join());
        close.join();
        assertTrue(repository.awaitClosed(Duration.ofSeconds(5)));

        RtpCooldownRepository restarted =
                repository(temporaryDirectory.resolve("cooldowns.db"));
        restarted.open(1_100L).join();
        assertEquals(0L, restarted.remainingMillis(player, 1_100L));
        restarted.close().join();
        assertTrue(restarted.awaitClosed(Duration.ofSeconds(5)));
    }

    private static RtpCooldownRepository repository(Path database) {
        return new RtpCooldownRepository(database, 5_000, 64);
    }
}
