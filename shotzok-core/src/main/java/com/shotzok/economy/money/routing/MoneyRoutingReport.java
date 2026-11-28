package com.shotzok.economy.money.routing;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

public record MoneyRoutingReport(
        MoneyRoutingStatus status,
        Instant checkedAt,
        List<String> findings,
        List<String> requiredActions
) {
    public MoneyRoutingReport {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(checkedAt, "checkedAt");
        findings = List.copyOf(Objects.requireNonNull(findings, "findings"));
        requiredActions = List.copyOf(Objects.requireNonNull(requiredActions, "requiredActions"));
    }

    public boolean safe() {
        return status == MoneyRoutingStatus.SAFE;
    }
}
