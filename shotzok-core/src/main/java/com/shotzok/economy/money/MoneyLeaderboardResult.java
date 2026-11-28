package com.shotzok.economy.money;

import java.util.List;
import java.util.Objects;

public record MoneyLeaderboardResult(
        MoneyBalanceStatus status,
        List<MoneyPlayerBalance> entries,
        String failureCode
) {
    public MoneyLeaderboardResult {
        Objects.requireNonNull(status, "status");
        entries = List.copyOf(entries);
        failureCode = failureCode == null ? "" : failureCode;
        if (status != MoneyBalanceStatus.AVAILABLE && !entries.isEmpty()) {
            throw new IllegalArgumentException("Unavailable leaderboard cannot expose rows.");
        }
    }
}
