package com.shotzok.economy.money;

import java.util.Objects;
import java.util.UUID;

/** Immutable read-side row for a real player Money account. */
public record MoneyPlayerBalance(UUID playerId, MoneyAmount balance) {
    public MoneyPlayerBalance {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(balance, "balance");
        if (!balance.isPositive()) {
            throw new IllegalArgumentException("Projected player balance must be positive.");
        }
    }
}
