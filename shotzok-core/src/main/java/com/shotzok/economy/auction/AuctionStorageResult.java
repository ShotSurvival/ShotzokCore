package com.shotzok.economy.auction;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

public record AuctionStorageResult(
        UUID subjectId,
        AuctionStorageStatus status,
        Optional<AuctionListingSnapshot> listing,
        Optional<AuctionDeliverySnapshot> delivery,
        String failureCode
) {
    public AuctionStorageResult {
        Objects.requireNonNull(subjectId, "subjectId");
        Objects.requireNonNull(status, "status");
        listing = Objects.requireNonNull(listing, "listing");
        delivery = Objects.requireNonNull(delivery, "delivery");
        failureCode = failureCode == null ? "" : failureCode;
        if (failureCode.length() > 96) {
            throw new IllegalArgumentException("Auction failure code is too long.");
        }
    }
}
