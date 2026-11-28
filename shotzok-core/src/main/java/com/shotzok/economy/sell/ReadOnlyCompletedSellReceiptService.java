package com.shotzok.economy.sell;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Non-downcastable forwarding view for completed Sell receipts.
 *
 * <p>The underlying persistence service also owns mutation operations. This
 * wrapper prevents consumers from acquiring that wider capability through the
 * read-only Phase 3 integration point.</p>
 */
public final class ReadOnlyCompletedSellReceiptService
        implements CompletedSellReceiptService {
    private final CompletedSellReceiptService delegate;

    public ReadOnlyCompletedSellReceiptService(
            CompletedSellReceiptService delegate
    ) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
    }

    @Override
    public CompletableFuture<List<CompletedSellReceipt>> receipts(
            UUID playerId,
            long afterSequence,
            int limit
    ) {
        return delegate.receipts(playerId, afterSequence, limit);
    }

    @Override
    public CompletableFuture<Optional<CompletedSellReceipt>> receipt(
            UUID saleId
    ) {
        return delegate.receipt(saleId);
    }

    @Override
    public CompletableFuture<List<CompletedSellReceipt>> recentReceipts(
            UUID playerId,
            long beforeSequence,
            int limit
    ) {
        return delegate.recentReceipts(playerId, beforeSequence, limit);
    }

    @Override
    public CompletableFuture<List<CompletedSellOutboxEvent>> replayCompleted(
            long afterSequence,
            int limit
    ) {
        return delegate.replayCompleted(afterSequence, limit);
    }

    @Override
    public CompletableFuture<CompletedSellStreamHead> completedStreamHead() {
        return delegate.completedStreamHead();
    }
}
