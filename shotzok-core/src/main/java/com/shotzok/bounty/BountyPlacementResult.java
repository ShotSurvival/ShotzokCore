package com.shotzok.bounty;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Outcome of a single bounty contribution. */
public record BountyPlacementResult(
        UUID contributionId,
        BountyStorageStatus status,
        Optional<BountyAggregateSnapshot> aggregate,
        String failureCode
) {
    public BountyPlacementResult {
        Objects.requireNonNull(contributionId, "contributionId");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(aggregate, "aggregate");
        Objects.requireNonNull(failureCode, "failureCode");
        if (status.settled() && aggregate.isEmpty()) {
            throw new IllegalArgumentException("A settled bounty placement must carry its aggregate.");
        }
    }

    public static BountyPlacementResult of(
            UUID contributionId,
            BountyStorageStatus status,
            BountyAggregateSnapshot aggregate,
            String failureCode
    ) {
        return new BountyPlacementResult(
                contributionId,
                status,
                Optional.ofNullable(aggregate),
                failureCode);
    }

    public static BountyPlacementResult failed(
            UUID contributionId,
            BountyStorageStatus status,
            String failureCode
    ) {
        return new BountyPlacementResult(contributionId, status, Optional.empty(), failureCode);
    }
}
