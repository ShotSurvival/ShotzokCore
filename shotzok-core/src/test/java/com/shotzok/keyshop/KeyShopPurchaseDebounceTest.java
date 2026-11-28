package com.shotzok.keyshop;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class KeyShopPurchaseDebounceTest {
    @Test
    void aSecondActionInsideTheWindowIsRefusedAndTheNextOneAfterItIsNot() {
        AtomicLong now = new AtomicLong(1_000L);
        KeyShopPurchaseDebounce debounce = new KeyShopPurchaseDebounce(now::get);
        UUID player = UUID.randomUUID();

        assertTrue(debounce.tryAcquire(player));
        now.addAndGet(KeyShopPurchaseDebounce.WINDOW_MILLIS - 1L);
        assertFalse(debounce.tryAcquire(player));
        // A refused click does not extend the window.
        now.addAndGet(1L);
        assertTrue(debounce.tryAcquire(player));
    }

    @Test
    void playersAreIndependent() {
        AtomicLong now = new AtomicLong(0L);
        KeyShopPurchaseDebounce debounce = new KeyShopPurchaseDebounce(now::get);

        assertTrue(debounce.tryAcquire(UUID.randomUUID()));
        assertTrue(debounce.tryAcquire(UUID.randomUUID()));
    }

    @Test
    void aClockThatStepsBackwardsNeverLocksAPlayerOut() {
        AtomicLong now = new AtomicLong(10_000L);
        KeyShopPurchaseDebounce debounce = new KeyShopPurchaseDebounce(now::get);
        UUID player = UUID.randomUUID();

        assertTrue(debounce.tryAcquire(player));
        now.set(5_000L);
        assertTrue(debounce.tryAcquire(player));
    }

    @Test
    void manyPlayersArePrunedWithoutLosingARecentAction() {
        AtomicLong now = new AtomicLong(0L);
        KeyShopPurchaseDebounce debounce = new KeyShopPurchaseDebounce(now::get);
        for (int index = 0; index < 200; index++) {
            assertTrue(debounce.tryAcquire(UUID.randomUUID()));
            now.addAndGet(KeyShopPurchaseDebounce.WINDOW_MILLIS);
        }
        UUID recent = UUID.randomUUID();
        assertTrue(debounce.tryAcquire(recent));
        assertTrue(debounce.tryAcquire(UUID.randomUUID()));
        assertFalse(debounce.tryAcquire(recent));
    }
}
