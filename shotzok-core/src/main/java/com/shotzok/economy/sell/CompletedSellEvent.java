package com.shotzok.economy.sell;

import java.util.Objects;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/**
 * Trusted Phase 2 notification emitted only from a durable completed receipt.
 * Phase 2 intentionally has no Challenge listener.
 */
public final class CompletedSellEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();
    private final CompletedSellReceipt receipt;

    public CompletedSellEvent(CompletedSellReceipt receipt) {
        super(false);
        this.receipt = Objects.requireNonNull(receipt, "receipt");
    }

    public CompletedSellReceipt receipt() {
        return receipt;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
