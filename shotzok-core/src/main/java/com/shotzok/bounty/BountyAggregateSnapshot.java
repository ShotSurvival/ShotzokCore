package com.shotzok.bounty;

import com.shotzok.economy.money.MoneyAmount;
import java.util.Objects;
import java.util.UUID;

/**
 * An immutable view of one target's authoritative bounty aggregate.
 *
 * <p>{@code version} increases by exactly one on every committed contribution and on every
 * committed payout, so it doubles as the optimistic claim token for settlement.</p>
 */
public record BountyAggregateSnapshot(
        UUID targetId,
        MoneyAmount total,
        long version,
        int contributionCount,
        long createdAtMillis,
        long updatedAtMillis
) {
    public BountyAggregateSnapshot {
        Objects.requireNonNull(targetId, "targetId");
        Objects.requireNonNull(total, "total");
        if (version < 1L) {
            throw new IllegalArgumentException("Bounty aggregate version must be positive.");
        }
        if (contributionCount < 0) {
            throw new IllegalArgumentException("Bounty contribution count cannot be negative.");
        }
        if (createdAtMillis < 0L || updatedAtMillis < createdAtMillis) {
            throw new IllegalArgumentException("Bounty aggregate timestamps are invalid.");
        }
    }

    public boolean active() {
        return total.isPositive();
    }
}
