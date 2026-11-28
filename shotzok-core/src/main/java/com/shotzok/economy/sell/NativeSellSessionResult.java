package com.shotzok.economy.sell;

import java.util.Objects;
import java.util.Optional;

public record NativeSellSessionResult(
        SellStorageStatus status,
        Optional<NativeSellSessionSnapshot> session,
        String failureCode
) {
    public NativeSellSessionResult {
        Objects.requireNonNull(status, "status");
        session = Objects.requireNonNull(session, "session");
        failureCode = failureCode == null ? "" : failureCode;
    }

    public boolean accepted() {
        return status == SellStorageStatus.APPLIED
                || status == SellStorageStatus.ALREADY_APPLIED;
    }
}
