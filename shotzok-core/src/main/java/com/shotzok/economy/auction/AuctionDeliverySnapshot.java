package com.shotzok.economy.auction;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

public record AuctionDeliverySnapshot(
        UUID deliveryId,
        UUID listingId,
        UUID ownerId,
        AuctionDeliveryKind kind,
        AuctionDeliveryState state,
        byte[] itemBytes,
        byte[] itemSha256,
        Optional<UUID> leaseToken,
        Instant createdAt,
        String failureCode
) {
    public AuctionDeliverySnapshot {
        Objects.requireNonNull(deliveryId, "deliveryId");
        Objects.requireNonNull(listingId, "listingId");
        Objects.requireNonNull(ownerId, "ownerId");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(itemBytes, "itemBytes");
        Objects.requireNonNull(itemSha256, "itemSha256");
        leaseToken = Objects.requireNonNull(leaseToken, "leaseToken");
        Objects.requireNonNull(createdAt, "createdAt");
        failureCode = failureCode == null ? "" : failureCode;
        if (itemBytes.length < 1 || itemSha256.length != 32) {
            throw new IllegalArgumentException("Invalid auction delivery payload.");
        }
        itemBytes = itemBytes.clone();
        itemSha256 = itemSha256.clone();
    }

    @Override
    public byte[] itemBytes() {
        return itemBytes.clone();
    }

    @Override
    public byte[] itemSha256() {
        return itemSha256.clone();
    }
}
