package com.shotzok.bounty;

import com.shotzok.economy.money.MoneyAmount;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/** One rendered row of the bounty read model. */
public record BountyIndexEntry(
        UUID targetId,
        String name,
        MoneyAmount total,
        long updatedAtMillis
) {
    public BountyIndexEntry {
        Objects.requireNonNull(targetId, "targetId");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(total, "total");
        if (!total.isPositive()) {
            throw new IllegalArgumentException("An indexed bounty must be positive.");
        }
    }

    /** The lower-case name used for case-insensitive search and by-name ordering. */
    public String normalizedName() {
        return name.toLowerCase(Locale.ROOT);
    }
}
