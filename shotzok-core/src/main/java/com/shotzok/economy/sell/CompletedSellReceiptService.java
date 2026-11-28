package com.shotzok.economy.sell;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Read-only durable Phase 3 integration boundary.
 *
 * <p>Consumers persist the highest processed outbox sequence and resume with
 * {@link #replayCompleted(long, int)}. Generic Money transactions are
 * deliberately absent from this contract.</p>
 */
public interface CompletedSellReceiptService {
    CompletableFuture<List<CompletedSellReceipt>> receipts(
            UUID playerId,
            long afterSequence,
            int limit);

    /** Newest-first page; {@code beforeSequence == 0} starts at the head. */
    CompletableFuture<List<CompletedSellReceipt>> recentReceipts(
            UUID playerId,
            long beforeSequence,
            int limit);

    CompletableFuture<Optional<CompletedSellReceipt>> receipt(UUID saleId);

    CompletableFuture<List<CompletedSellOutboxEvent>> replayCompleted(
            long afterSequence,
            int limit);

    CompletableFuture<CompletedSellStreamHead> completedStreamHead();
}
