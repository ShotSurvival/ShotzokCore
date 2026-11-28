package com.shotzok.economy.auction;

import com.shotzok.economy.money.MoneyAmount;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

public record AuctionListingSnapshot(
        long sequence,
        UUID listingId,
        UUID sellerId,
        MoneyAmount price,
        String materialKey,
        int quantity,
        int serializationVersion,
        int serverDataVersion,
        byte[] itemBytes,
        byte[] itemSha256,
        AuctionListingState state,
        int revision,
        Instant createdAt,
        Instant expiresAt,
        Optional<UUID> buyerId,
        Optional<UUID> purchaseOperationId,
        String failureCode
) {
    public AuctionListingSnapshot {
        Objects.requireNonNull(listingId, "listingId");
        Objects.requireNonNull(sellerId, "sellerId");
        Objects.requireNonNull(price, "price");
        Objects.requireNonNull(materialKey, "materialKey");
        Objects.requireNonNull(itemBytes, "itemBytes");
        Objects.requireNonNull(itemSha256, "itemSha256");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(expiresAt, "expiresAt");
        buyerId = Objects.requireNonNull(buyerId, "buyerId");
        purchaseOperationId = Objects.requireNonNull(purchaseOperationId, "purchaseOperationId");
        failureCode = failureCode == null ? "" : failureCode;
        if (sequence < 1 || revision < 0 || serializationVersion != 1
                || serverDataVersion < 1
                || itemBytes.length < 1 || itemSha256.length != 32) {
            throw new IllegalArgumentException("Invalid stored auction listing.");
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
