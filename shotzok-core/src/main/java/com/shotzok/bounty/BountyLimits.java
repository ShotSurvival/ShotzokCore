package com.shotzok.bounty;

import com.shotzok.economy.money.MoneyAmount;
import java.util.Objects;

/** Every bounded quantity the Bounty feature is allowed to hold or accept. */
public record BountyLimits(
        MoneyAmount minimumContribution,
        MoneyAmount maximumContribution,
        MoneyAmount maximumAggregate,
        int maximumIndexedBounties,
        int maximumQueryLength
) {
    public static final int HARD_INDEX_CEILING = 10_000;

    public BountyLimits {
        Objects.requireNonNull(minimumContribution, "minimumContribution");
        Objects.requireNonNull(maximumContribution, "maximumContribution");
        Objects.requireNonNull(maximumAggregate, "maximumAggregate");
        if (!minimumContribution.isPositive()) {
            throw new IllegalArgumentException("The minimum bounty contribution must be positive.");
        }
        if (maximumContribution.compareTo(minimumContribution) < 0) {
            throw new IllegalArgumentException(
                    "The maximum bounty contribution must not be below the minimum.");
        }
        if (maximumAggregate.compareTo(maximumContribution) < 0) {
            throw new IllegalArgumentException(
                    "The maximum aggregate bounty must not be below the maximum contribution.");
        }
        if (maximumIndexedBounties < 45 || maximumIndexedBounties > HARD_INDEX_CEILING) {
            throw new IllegalArgumentException(
                    "The indexed bounty bound must be between 45 and " + HARD_INDEX_CEILING + ".");
        }
        if (maximumQueryLength < 1 || maximumQueryLength > 64) {
            throw new IllegalArgumentException(
                    "The bounty query length bound must be between 1 and 64.");
        }
    }
}
