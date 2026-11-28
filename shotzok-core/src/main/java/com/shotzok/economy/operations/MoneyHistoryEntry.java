package com.shotzok.economy.operations;

import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.MoneyOperationType;
import com.shotzok.economy.money.MoneyTransactionReason;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record MoneyHistoryEntry(
        UUID operationId,
        Instant timestamp,
        MoneyAmount absoluteDelta,
        boolean credit,
        MoneyTransactionReason reason,
        MoneyOperationType operationType,
        String actorSummary
) {
    public MoneyHistoryEntry {
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(timestamp, "timestamp");
        Objects.requireNonNull(absoluteDelta, "absoluteDelta");
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(operationType, "operationType");
        actorSummary = actorSummary == null ? "" : actorSummary;
        if (!absoluteDelta.isPositive() || actorSummary.length() > 192) {
            throw new IllegalArgumentException("Invalid bounded Money history entry.");
        }
    }
}
