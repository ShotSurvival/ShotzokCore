package com.shotzok.bounty;

import com.shotzok.economy.money.MoneyAmount;
import java.util.List;
import java.util.Objects;

/**
 * Proof that active bounty liabilities exactly equal the bounty escrow backing.
 *
 * <p>{@code liabilities} is the sum of every active aggregate, {@code contributionBacking}
 * is the sum of every unsettled contribution, and {@code escrowBalance} is the authoritative
 * Money projection for the bounty escrow account. All three must agree exactly.</p>
 */
public record BountyReconciliationReport(
        boolean available,
        MoneyAmount liabilities,
        MoneyAmount contributionBacking,
        MoneyAmount escrowBalance,
        int activeBountyCount,
        List<String> violations
) {
    public BountyReconciliationReport {
        Objects.requireNonNull(liabilities, "liabilities");
        Objects.requireNonNull(contributionBacking, "contributionBacking");
        Objects.requireNonNull(escrowBalance, "escrowBalance");
        violations = List.copyOf(Objects.requireNonNull(violations, "violations"));
        if (activeBountyCount < 0) {
            throw new IllegalArgumentException("Active bounty count cannot be negative.");
        }
    }

    public static BountyReconciliationReport unavailable(String reason) {
        return new BountyReconciliationReport(
                false,
                MoneyAmount.ZERO,
                MoneyAmount.ZERO,
                MoneyAmount.ZERO,
                0,
                List.of(reason));
    }

    /** True only when every backing figure agrees and no violation was recorded. */
    public boolean exact() {
        return available
                && violations.isEmpty()
                && liabilities.equals(escrowBalance)
                && contributionBacking.equals(escrowBalance);
    }
}
