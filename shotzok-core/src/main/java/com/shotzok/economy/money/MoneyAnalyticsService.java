package com.shotzok.economy.money;

import java.time.Instant;
import java.util.concurrent.CompletableFuture;

/**
 * Read-only aggregates over the Money ledger for staff analytics.
 *
 * <p>Every query runs on the Money service's own worker, through its single
 * connection, and only ever issues {@code SELECT}s. Nothing here writes to
 * {@code money.db}, and no second connection to it is opened. A query is
 * refused (the future fails) while Money is not serving reads.
 */
public interface MoneyAnalyticsService {
    /** Sum of every player account's projected balance, in cents. */
    CompletableFuture<Long> playerMoneySupplyCents();

    /**
     * Posted ledger activity decided in {@code [from, to)}.
     *
     * @param topSellers how many sellers to rank by Sell payout (0-10)
     */
    CompletableFuture<MoneyActivity> activity(Instant from, Instant to, int topSellers);

    /** Current balances, genuine sources/sinks, durable outcomes and material price comparisons. */
    default CompletableFuture<MoneyEconomyInsights> insights(Instant from, Instant to,
            Instant previousFrom, Instant previousTo) {
        return CompletableFuture.failedFuture(new UnsupportedOperationException("economy insights unavailable"));
    }
}
