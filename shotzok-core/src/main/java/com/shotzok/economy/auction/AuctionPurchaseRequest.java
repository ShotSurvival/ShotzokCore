package com.shotzok.economy.auction;

import java.util.Objects;
import java.util.UUID;

public record AuctionPurchaseRequest(
        UUID operationId,
        UUID listingId,
        int expectedRevision,
        UUID buyerId
) {
    public AuctionPurchaseRequest {
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(listingId, "listingId");
        Objects.requireNonNull(buyerId, "buyerId");
        if (expectedRevision < 0) {
            throw new IllegalArgumentException("Auction listing revision cannot be negative.");
        }
    }
}
