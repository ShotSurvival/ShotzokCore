package com.shotzok.economy.operations;

import com.shotzok.economy.money.MoneyIntegrityStatus;
import com.shotzok.economy.money.MoneyServiceState;
import com.shotzok.economy.money.routing.MoneyRoutingStatus;
import java.time.Instant;
import java.util.Objects;

public record MoneyOperatorHealth(
        MoneyServiceState serviceState,
        MoneyRoutingStatus routingStatus,
        int queuedOperations,
        int queueCapacity,
        long acceptedOperations,
        long completedOperations,
        long rejectedOperations,
        MoneyIntegrityStatus integrityStatus,
        Instant integrityCheckedAt,
        long verifiedBackupCount
) {
    public MoneyOperatorHealth {
        Objects.requireNonNull(serviceState, "serviceState");
        Objects.requireNonNull(routingStatus, "routingStatus");
        Objects.requireNonNull(integrityStatus, "integrityStatus");
        Objects.requireNonNull(integrityCheckedAt, "integrityCheckedAt");
        if (queuedOperations < 0 || queueCapacity < 1 || queuedOperations > queueCapacity
                || acceptedOperations < 0L || completedOperations < 0L
                || rejectedOperations < 0L || verifiedBackupCount < 0L) {
            throw new IllegalArgumentException("Invalid Money operator health snapshot.");
        }
    }
}
