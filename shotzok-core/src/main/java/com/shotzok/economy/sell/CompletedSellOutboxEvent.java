package com.shotzok.economy.sell;

import java.util.Objects;
import java.util.UUID;

/**
 * Durable ordered delivery envelope for trusted completed-sell receipts.
 * Consumers must persist the last processed sequence and tolerate replay.
 */
public record CompletedSellOutboxEvent(
        long sequence,
        UUID eventId,
        CompletedSellReceipt receipt
) {
    public CompletedSellOutboxEvent {
        if (sequence <= 0L) {
            throw new IllegalArgumentException("Completed sell outbox sequence must be positive.");
        }
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(receipt, "receipt");
    }
}
