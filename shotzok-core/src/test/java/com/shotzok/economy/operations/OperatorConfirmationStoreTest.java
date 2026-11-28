package com.shotzok.economy.operations;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

final class OperatorConfirmationStoreTest {
    @Test
    void tokenIsActorBoundSingleUseAndUnpredictablySized() {
        MutableClock clock = new MutableClock(1_000L);
        OperatorConfirmationStore store =
                new OperatorConfirmationStore(2, clock, new SecureRandom());
        OperatorConfirmationStore.Issued issued =
                store.issue("PLAYER:a", 2_000L, "payload");
        assertNotNull(issued);
        assertFalse(issued.replaced());
        assertTrue(issued.token().matches("[A-Za-z0-9_-]{24}"));
        assertNull(store.take(issued.token(), "PLAYER:b", String.class));
        assertEquals("payload", store.take(issued.token(), "PLAYER:a", String.class));
        assertNull(store.take(issued.token(), "PLAYER:a", String.class));
    }

    @Test
    void expiryCapacityAndActorInvalidationAreBounded() {
        MutableClock clock = new MutableClock(1_000L);
        OperatorConfirmationStore store =
                new OperatorConfirmationStore(1, clock, new SecureRandom());
        OperatorConfirmationStore.Issued issued =
                store.issue("PLAYER:a", 1_100L, "first");
        assertNull(store.issue("PLAYER:b", 2_000L, "second"));
        store.invalidateActor("PLAYER:a");
        assertEquals(0, store.size());
        String expiring = store.issue("PLAYER:a", 1_100L, "value").token();
        clock.millis = 1_101L;
        assertNull(store.take(expiring, "PLAYER:a", String.class));
        assertEquals(0, store.size());
        assertNull(store.issue("PLAYER:a", 1_101L, "already expired"));
        assertNotNull(issued);
    }

    @Test
    void concurrentDoubleConfirmationHasOneWinner() throws Exception {
        MutableClock clock = new MutableClock(1_000L);
        OperatorConfirmationStore store =
                new OperatorConfirmationStore(4, clock, new SecureRandom());
        String token = store.issue("CONSOLE", 2_000L, "payload").token();
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(8)) {
            List<Future<String>> futures = new ArrayList<>();
            for (int index = 0; index < 8; index++) {
                futures.add(executor.submit(() -> {
                    start.await();
                    return store.take(token, "CONSOLE", String.class);
                }));
            }
            start.countDown();
            int winners = 0;
            for (Future<String> future : futures) {
                if ("payload".equals(future.get())) {
                    winners++;
                }
            }
            assertEquals(1, winners);
        }
    }

    @Test
    void newestSameTypePreviewReplacesOnlyThatActorsPreviousPreview() {
        MutableClock clock = new MutableClock(1_000L);
        OperatorConfirmationStore store =
                new OperatorConfirmationStore(4, clock, new SecureRandom());

        OperatorConfirmationStore.Issued first =
                store.issue("PLAYER:a", 2_000L, "first");
        OperatorConfirmationStore.Issued second =
                store.issue("PLAYER:a", 2_000L, "second");

        assertFalse(first.replaced());
        assertTrue(second.replaced());
        assertNull(store.take(first.token(), "PLAYER:a", String.class));
        assertEquals("second", store.takeForActor("PLAYER:a", String.class));
        assertNull(store.takeForActor("PLAYER:a", String.class));
    }

    @Test
    void pendingTypesAreIsolatedAndCanBeCancelledWithoutToken() {
        MutableClock clock = new MutableClock(1_000L);
        OperatorConfirmationStore store =
                new OperatorConfirmationStore(4, clock, new SecureRandom());
        store.issue("PLAYER:a", 2_000L, "money");
        store.issue("PLAYER:a", 2_000L, Integer.valueOf(7));

        assertTrue(store.cancelForActor("PLAYER:a", String.class));
        assertFalse(store.cancelForActor("PLAYER:a", String.class));
        assertNull(store.takeForActor("PLAYER:a", String.class));
        assertEquals(7, store.takeForActor("PLAYER:a", Integer.class));
    }

    private static final class MutableClock extends Clock {
        private volatile long millis;

        private MutableClock(long millis) {
            this.millis = millis;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(millis);
        }

        @Override
        public long millis() {
            return millis;
        }
    }
}
