package com.shotzok.economy.auction;

import com.shotzok.economy.money.MoneyAmount;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record AuctionSellerNotificationSnapshot(
        long sequence,
        UUID notificationId,
        UUID listingId,
        UUID sellerId,
        MoneyAmount received,
        Instant createdAt
) {
    public AuctionSellerNotificationSnapshot {
        Objects.requireNonNull(notificationId, "notificationId");
        Objects.requireNonNull(listingId, "listingId");
        Objects.requireNonNull(sellerId, "sellerId");
        Objects.requireNonNull(received, "received");
        Objects.requireNonNull(createdAt, "createdAt");
        if (sequence < 1 || !received.isPositive()) {
            throw new IllegalArgumentException("Invalid auction seller notification.");
        }
    }
}
