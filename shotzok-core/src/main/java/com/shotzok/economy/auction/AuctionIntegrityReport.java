package com.shotzok.economy.auction;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

public record AuctionIntegrityReport(
        Instant checkedAt,
        boolean healthy,
        long listingCount,
        long deliveryCount,
        long violationCount,
        List<String> violations
) {
    public AuctionIntegrityReport {
        Objects.requireNonNull(checkedAt, "checkedAt");
        violations = List.copyOf(Objects.requireNonNull(violations, "violations"));
        if (listingCount < 0 || deliveryCount < 0 || violationCount < 0
                || healthy == (violationCount > 0)
                || violationCount < violations.size()) {
            throw new IllegalArgumentException("Invalid auction integrity report.");
        }
    }
}
