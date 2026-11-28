package com.shotzok.economy.money;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record MoneyTransactionResult(
        UUID transactionId,
        MoneyTransactionStatus status,
        MoneyTransactionStatus originalStatus,
        Instant completedAt,
        String failureCode
) {
    public MoneyTransactionResult {
        Objects.requireNonNull(transactionId, "transactionId");
        Objects.requireNonNull(status, "status");
        originalStatus = originalStatus == null ? status : originalStatus;
        Objects.requireNonNull(completedAt, "completedAt");
        failureCode = failureCode == null ? "" : failureCode;
    }

    public boolean applied() {
        return status == MoneyTransactionStatus.APPLIED
                || status == MoneyTransactionStatus.ALREADY_APPLIED;
    }
}
