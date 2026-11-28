package com.shotzok.economy.money;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

public record MoneyIntegrityReport(
        MoneyIntegrityStatus status,
        Instant checkedAt,
        long accountCount,
        long transactionCount,
        long ledgerEntryCount,
        long balanceMismatchCount,
        List<String> violations,
        boolean violationsTruncated
) {
    public MoneyIntegrityReport {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(checkedAt, "checkedAt");
        violations = List.copyOf(Objects.requireNonNull(violations, "violations"));
    }

    public boolean healthy() {
        return status == MoneyIntegrityStatus.HEALTHY;
    }
}
