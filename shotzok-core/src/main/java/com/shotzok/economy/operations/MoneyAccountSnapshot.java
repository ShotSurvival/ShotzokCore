package com.shotzok.economy.operations;

import com.shotzok.economy.money.MoneyAmount;
import java.util.Objects;
import java.util.UUID;

public record MoneyAccountSnapshot(
        UUID playerId,
        MoneyAmount balance,
        long revision,
        boolean blocked
) {
    public MoneyAccountSnapshot {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(balance, "balance");
        if (revision < 0L) {
            throw new IllegalArgumentException("Money account revision cannot be negative.");
        }
    }
}
