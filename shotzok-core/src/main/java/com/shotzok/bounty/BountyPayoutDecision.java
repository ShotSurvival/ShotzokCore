package com.shotzok.bounty;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Who a death pays, and why. */
public record BountyPayoutDecision(
        Optional<UUID> recipientId,
        BountyPayoutCause cause
) {
    public BountyPayoutDecision {
        Objects.requireNonNull(recipientId, "recipientId");
        Objects.requireNonNull(cause, "cause");
        if (cause.pays() != recipientId.isPresent()) {
            throw new IllegalArgumentException(
                    "A paying bounty decision must name exactly one recipient.");
        }
    }

    static BountyPayoutDecision pay(UUID recipientId, BountyPayoutCause cause) {
        return new BountyPayoutDecision(Optional.of(recipientId), cause);
    }

    static BountyPayoutDecision skip(BountyPayoutCause cause) {
        return new BountyPayoutDecision(Optional.empty(), cause);
    }

    public boolean pays() {
        return cause.pays();
    }
}
