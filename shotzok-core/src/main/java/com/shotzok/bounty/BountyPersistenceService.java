package com.shotzok.bounty;

import com.shotzok.economy.money.MoneyAmount;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * The only bounty access path to authoritative storage.
 *
 * <p>Commands, GUIs and listeners depend on this typed boundary and never touch JDBC. Every
 * method completes off the Paper main thread; callers must hop back before touching Bukkit.</p>
 */
public interface BountyPersistenceService {
    /**
     * Atomically debits {@code contributorId}, credits the bounty escrow, appends the
     * contribution record and advances the target aggregate, in one durable commit.
     *
     * <p>Retrying with the same {@code contributionId} is idempotent and never debits twice.</p>
     */
    CompletableFuture<BountyPlacementResult> place(
            UUID contributionId,
            UUID targetId,
            UUID contributorId,
            MoneyAmount amount,
            MoneyAmount maximumAggregate);

    /**
     * Atomically claims the target's complete current bounty, clears that exact aggregate
     * version, debits the bounty escrow, credits {@code recipientId} even while offline, and
     * appends a durable payout record, in one commit.
     *
     * <p>Returns {@link BountyStorageStatus#NO_BOUNTY} without moving any Money when the
     * target holds no active bounty. Replaying a settled version is idempotent.</p>
     */
    CompletableFuture<BountyPayoutResult> payout(UUID targetId, UUID recipientId, String cause);

    /** Bounded authoritative read of active aggregates, used to rebuild the RAM index. */
    CompletableFuture<List<BountyAggregateSnapshot>> activeBounties(int limit);

    /** Proves that active bounty liabilities equal the bounty escrow backing. */
    CompletableFuture<BountyReconciliationReport> reconcile();
}
