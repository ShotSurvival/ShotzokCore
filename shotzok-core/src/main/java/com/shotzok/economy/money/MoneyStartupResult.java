package com.shotzok.economy.money;

import java.util.Objects;

public record MoneyStartupResult(
        MoneyServiceState state,
        MoneyIntegrityReport integrityReport,
        String failureCode,
        String diagnostic
) {
    public MoneyStartupResult {
        Objects.requireNonNull(state, "state");
        failureCode = failureCode == null ? "" : failureCode;
        diagnostic = diagnostic == null ? "" : diagnostic;
    }

    public boolean storageHealthy() {
        return integrityReport != null && integrityReport.healthy();
    }
}
