package com.shotzok.keyshop;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * Swallows a second shop action from the same player that lands within a few
 * hundred milliseconds of the first.
 *
 * <p>Only the no-confirm path needs this. A confirm screen already spends at
 * most one purchase, but with {@code confirm.enabled: false} - and always for
 * an owned cosmetic, which toggles without confirmation - a click acts
 * directly on the category screen. That screen is rebuilt a tick after the
 * action, so a fast second click still lands on the old icons and would buy
 * gear twice or toggle a cosmetic straight back off. Main thread only.
 */
final class KeyShopPurchaseDebounce {
    static final long WINDOW_MILLIS = 350L;
    private static final int PRUNE_THRESHOLD = 64;

    private final Map<UUID, Long> lastAction = new HashMap<>();
    private final LongSupplier clock;

    KeyShopPurchaseDebounce() {
        this(System::currentTimeMillis);
    }

    KeyShopPurchaseDebounce(LongSupplier clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Records an action for this player and says whether it may proceed.
     * A refused action does not extend the window, so a player who keeps
     * clicking is let through again once the window after the accepted action
     * has passed.
     */
    boolean tryAcquire(UUID player) {
        long now = clock.getAsLong();
        Long previous = lastAction.get(player);
        if (previous != null && now - previous >= 0L && now - previous < WINDOW_MILLIS) {
            return false;
        }
        if (lastAction.size() >= PRUNE_THRESHOLD) {
            lastAction.values().removeIf(at -> now - at >= WINDOW_MILLIS || now - at < 0L);
        }
        lastAction.put(player, now);
        return true;
    }

    void forget(UUID player) {
        lastAction.remove(player);
    }
}
