package com.shotzok.bounty;

import com.shotzok.economy.money.MoneyAmount;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Outcome of settling a target's complete bounty to exactly one recipient. */
public record BountyPayoutResult(
        UUID targetId,
        Optional<UUID> payoutId,
        BountyStorageStatus status,
        UUID recipientId,
        MoneyAmount amount,
        String failureCode
) {
    public BountyPayoutResult {
        Objects.requireNonNull(targetId, "targetId");
        Objects.requireNonNull(payoutId, "payoutId");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(recipientId, "recipientId");
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(failureCode, "failureCode");
        if (status.settled() && (payoutId.isEmpty() || !amount.isPositive())) {
            throw new IllegalArgumentException("A settled bounty payout must carry its id and amount.");
        }
    }

    public static BountyPayoutResult settled(
            UUID targetId,
            UUID payoutId,
            BountyStorageStatus status,
            UUID recipientId,
            MoneyAmount amount
    ) {
        return new BountyPayoutResult(
                targetId,
                Optional.of(payoutId),
                status,
                recipientId,
                amount,
                "");
    }

    public static BountyPayoutResult unsettled(
            UUID targetId,
            BountyStorageStatus status,
            UUID recipientId,
            String failureCode
    ) {
        return new BountyPayoutResult(
                targetId,
                Optional.empty(),
                status,
                recipientId,
                MoneyAmount.ZERO,
                failureCode);
    }
}
