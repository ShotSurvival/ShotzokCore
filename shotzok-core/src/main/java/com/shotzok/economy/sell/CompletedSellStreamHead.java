package com.shotzok.economy.sell;

/**
 * Stable identity and current durable high watermark of the completed-sell
 * outbox. Consumers must reject identity changes and watermark regressions.
 */
public record CompletedSellStreamHead(
        String sourceDatabaseId,
        long highWatermark
) {
    public CompletedSellStreamHead {
        if (sourceDatabaseId == null || !sourceDatabaseId.matches("[0-9a-f]{32}")) {
            throw new IllegalArgumentException("Completed sell source database ID is invalid.");
        }
        if (highWatermark < 0L) {
            throw new IllegalArgumentException(
                    "Completed sell outbox high watermark cannot be negative.");
        }
    }
}
