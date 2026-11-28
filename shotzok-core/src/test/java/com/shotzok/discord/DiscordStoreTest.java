package com.shotzok.discord;

import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class DiscordStoreTest {
    @TempDir Path directory;
    static final String USER = "123456789012345678", OTHER = "123456789012345679";
    @Test void watchesPreferencesAndCaseStatusSurviveRestart() throws Exception {
        long id;
        try (var store = new DiscordStore()) {
            store.open(directory).get();
            var watch = store.addWatch(USER, "diamond sword", 42).get(); id = watch.id();
            fails("watch-duplicate", store.addWatch(USER, " DIAMOND   SWORD ", 42));
            assertEquals(42, store.watches(USER).get().getFirst().cursor());
            assertFalse(store.notifications(USER, "events", false).get());
            store.setNotifications(USER, "events", true).get();
            assertFalse(store.observeReportStatus("RPT-test", "OPEN").get());
            assertTrue(store.observeReportStatus("RPT-test", "INVESTIGATING").get());
            store.advanceWatch(id, 41, 45).get();
            assertEquals(42, store.watches(USER).get().getFirst().cursor());
            store.advanceWatch(id, 42, 45).get();
        }
        try (var store = new DiscordStore()) {
            store.open(directory).get();
            assertEquals(45, store.watches(USER).get().getFirst().cursor());
            assertTrue(store.notifications(USER, "events", false).get());
            assertFalse(store.observeReportStatus("RPT-test", "INVESTIGATING").get());
            assertFalse(store.removeWatch(OTHER, id).get());
            assertTrue(store.removeWatch(USER, id).get());
            assertTrue(store.watches(USER).get().isEmpty());
        }
    }
    @Test void fiveLetterCodeLinksImmediatelyCaseInsensitivelyAndCannotBeReused() throws Exception {
        try (var store = new DiscordStore()) {
            store.open(directory).get(); UUID player = UUID.randomUUID();
            String code = store.begin(player, 300).get();
            assertTrue(code.matches("[A-Z]{5}"));
            assertNull(store.minecraft(USER).get());
            var link = store.redeem(" " + code.toLowerCase(Locale.ROOT) + " ", USER).get();
            assertEquals(new DiscordStore.Link(player, USER), link);
            assertEquals(player, store.minecraft(USER).get());
            assertEquals(USER, store.discord(player).get());
            fails("invalid-code", store.redeem(code, OTHER));
            assertThrows(ExecutionException.class, () -> store.begin(player, 300).get());
        }
    }
    @Test void competingClaimsHaveOneWinner() throws Exception {
        try (var store = new DiscordStore()) {
            store.open(directory).get(); String code = store.begin(UUID.randomUUID(), 300).get();
            var first = store.redeem(code, USER); var second = store.redeem(code, OTHER);
            assertEquals(USER, first.get().discord()); assertThrows(ExecutionException.class, second::get);
            assertNull(store.minecraft(OTHER).get());
        }
    }
    @Test void oneDiscordAccountCannotLinkTwoMinecraftAccounts() throws Exception {
        var clock = new MutableClock();
        try (var store = new DiscordStore(clock)) {
            store.open(directory).get();
            String a = store.begin(UUID.randomUUID(), 300).get(), b = store.begin(UUID.randomUUID(), 300).get();
            store.redeem(a, USER).get(); clock.millis += 60_000;
            fails("already-linked", store.redeem(b, USER));
            assertEquals(OTHER, store.redeem(b, OTHER).get().discord());
        }
    }
    @Test void expiredCodesAreRejected() throws Exception {
        var clock = new MutableClock();
        try (var store = new DiscordStore(clock)) {
            store.open(directory).get(); String code = store.begin(UUID.randomUUID(), 60).get();
            clock.millis += 60_000;
            fails("invalid-code", store.redeem(code, USER));
        }
    }
    @Test void restartPreservesLinksAndMessageIdsButExpiresPendingCodes() throws Exception {
        UUID player = UUID.randomUUID(); String pending;
        try (var store = new DiscordStore()) {
            store.open(directory).get(); var code = store.begin(player, 300).get();
            store.redeem(code, USER).get();
            pending = store.begin(UUID.randomUUID(), 300).get();
            store.delivered("report:RPT-test", USER, OTHER, "12").get();
        }
        try (var store = new DiscordStore()) {
            store.open(directory).get();
            assertEquals(player, store.minecraft(USER).get());
            assertEquals(new DiscordStore.Delivery(USER, OTHER, "12"), store.delivery("report:RPT-test").get());
            fails("invalid-code", store.redeem(pending, OTHER));
        }
    }
    @Test void unlinkCooldownCoversBothAccountsAndSurvivesRestart() throws Exception {
        var clock = new MutableClock(); UUID player = UUID.randomUUID();
        try (var store = new DiscordStore(clock)) {
            store.open(directory).get(); store.redeem(store.begin(player, 300).get(), USER).get();
            assertTrue(store.unlink(player, 300).get()); clock.millis += 60_000;
            assertNull(store.minecraft(USER).get());
            assertThrows(ExecutionException.class, () -> store.begin(player, 300).get());
            String code = store.begin(UUID.randomUUID(), 300).get(); fails("already-linked", store.redeem(code, USER));
        }
        try (var store = new DiscordStore(clock)) {
            store.open(directory).get(); assertThrows(ExecutionException.class, () -> store.begin(player, 300).get());
            clock.millis += 301_000; assertNotNull(store.begin(player, 300).get());
        }
    }
    @Test void replacementInvalidatesPreviousCode() throws Exception {
        var clock = new MutableClock();
        try (var store = new DiscordStore(clock)) {
            store.open(directory).get(); UUID player = UUID.randomUUID();
            String old = store.begin(player, 300).get(), current = store.begin(player, 300).get();
            assertNotEquals(old, current); fails("invalid-code", store.redeem(old, USER));
            clock.millis += 60_000;
            assertEquals(player, store.redeem(current, USER).get().minecraft());
        }
    }
    @Test void codeCollisionsRetryWithoutOverwritingAnotherPlayersCode() throws Exception {
        var random = org.mockito.Mockito.mock(java.security.SecureRandom.class);
        var count = new java.util.concurrent.atomic.AtomicInteger();
        org.mockito.Mockito.when(random.nextInt(26)).thenAnswer(invocation -> count.getAndIncrement() < 10 ? 0 : 1);
        try (var store = new DiscordStore(new MutableClock(), random)) {
            store.open(directory).get(); UUID first = UUID.randomUUID(), second = UUID.randomUUID();
            assertEquals("AAAAA", store.begin(first, 300).get());
            assertEquals("BBBBB", store.begin(second, 300).get());
            assertEquals(first, store.redeem("AAAAA", USER).get().minecraft());
            assertEquals(second, store.redeem("BBBBB", OTHER).get().minecraft());
        }
    }
    @Test void failedAttemptCooldownSurvivesRestartAndExpiresAtBoundary() throws Exception {
        var clock = new MutableClock();
        try (var store = new DiscordStore(clock)) {
            store.open(directory).get(); fails("invalid-code", store.redeem("invalid", USER));
            fails("rate-limited", store.redeem("ABCDE", USER));
        }
        try (var store = new DiscordStore(clock)) {
            store.open(directory).get(); String code = store.begin(UUID.randomUUID(), 300).get();
            fails("rate-limited", store.redeem(code, USER));
            clock.millis += 60_000; assertEquals(USER, store.redeem(code, USER).get().discord());
        }
    }
    @Test void globalAttemptBudgetBoundsGuessesAcrossDiscordAccounts() throws Exception {
        var clock = new MutableClock();
        try (var store = new DiscordStore(clock)) {
            store.open(directory).get(); String code = store.begin(UUID.randomUUID(), 300).get();
            for (int i = 0; i < 30; i++) fails("invalid-code", store.redeem("bad", Long.toString(223456789012345670L + i)));
            fails("rate-limited", store.redeem(code, USER));
            clock.millis += 60_000; assertEquals(USER, store.redeem(code, USER).get().discord());
        }
    }
    @Test void persistenceFailureRollsBackBothLinkAndCodeConsumption() throws Exception {
        try (var store = new DiscordStore()) {
            store.open(directory).get(); UUID player = UUID.randomUUID(); String code = store.begin(player, 300).get();
            try (var db = java.sql.DriverManager.getConnection("jdbc:sqlite:" + directory.resolve("discord.db")); var statement = db.createStatement()) {
                statement.execute("CREATE TRIGGER fail_pending_delete BEFORE DELETE ON pending BEGIN SELECT RAISE(ABORT,'test failure'); END");
                assertThrows(ExecutionException.class, () -> store.redeem(code, USER).get());
                assertNull(store.minecraft(USER).get()); assertNull(store.discord(player).get());
                statement.execute("DROP TRIGGER fail_pending_delete");
            }
            assertEquals(player, store.redeem(code, OTHER).get().minecraft());
        }
    }
    private static void fails(String expected, CompletableFuture<?> result) {
        assertEquals(expected, assertThrows(ExecutionException.class, result::get).getCause().getMessage());
    }
    @Test void databaseStoresCodeDigestsAndExclusiveProcessLock() throws Exception {
        try (var store = new DiscordStore()) {
            store.open(directory).get(); String code = store.begin(UUID.randomUUID(), 300).get();
            try (var db = java.sql.DriverManager.getConnection("jdbc:sqlite:" + directory.resolve("discord.db"));
                 var stmt = db.createStatement(); var rows = stmt.executeQuery("SELECT code_hash FROM pending")) {
                assertTrue(rows.next()); assertEquals(DiscordStore.hash(code), rows.getString(1)); assertNotEquals(code, rows.getString(1));
            }
            var second = new DiscordStore();
            try { assertThrows(ExecutionException.class, () -> second.open(directory).get()); }
            finally { second.close(); }
        }
    }
    @Test void snowflakeValidationRejectsOverflowAndInjection() {
        for (String id : List.of("-1", "1; DROP TABLE links", "99999999999999999999", "", "000000000000000000"))
            assertThrows(IllegalArgumentException.class, () -> DiscordStore.snowflake(id));
        assertDoesNotThrow(() -> DiscordStore.snowflake(USER));
    }
    static class MutableClock extends Clock {
        long millis = 1_700_000_000_000L;
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return Instant.ofEpochMilli(millis); }
        @Override public long millis() { return millis; }
    }
}
