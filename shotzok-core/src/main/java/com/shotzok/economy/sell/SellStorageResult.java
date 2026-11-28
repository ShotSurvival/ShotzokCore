package com.shotzok.economy.sell;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

public record SellStorageResult(
        UUID saleId,
        SellStorageStatus status,
        Optional<SellSagaSnapshot> saga,
        String failureCode
) {
    public SellStorageResult {
        Objects.requireNonNull(saleId, "saleId");
        Objects.requireNonNull(status, "status");
        saga = Objects.requireNonNull(saga, "saga");
        failureCode = failureCode == null ? "" : failureCode;
    }

    public boolean accepted() {
        return status == SellStorageStatus.APPLIED || status == SellStorageStatus.ALREADY_APPLIED;
    }
}
