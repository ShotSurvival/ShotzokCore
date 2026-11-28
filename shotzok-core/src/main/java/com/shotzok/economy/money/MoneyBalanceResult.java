package com.shotzok.economy.money;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

public record MoneyBalanceResult(
        UUID playerId,
        MoneyBalanceStatus status,
        Optional<MoneyAmount> balance,
        String failureCode
) {
    public MoneyBalanceResult {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(status, "status");
        balance = Objects.requireNonNull(balance, "balance");
        failureCode = failureCode == null ? "" : failureCode;
        if ((status == MoneyBalanceStatus.AVAILABLE) != balance.isPresent()) {
            throw new IllegalArgumentException(
                    "Only an AVAILABLE Money balance result may expose a balance.");
        }
    }
}
