package com.shotzok.economy.auction;

import com.shotzok.economy.money.MoneyAmount;
import java.time.Instant;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;

public record AuctionPreparedListing(
        UUID listingId,
        UUID sellerId,
        MoneyAmount price,
        String materialKey,
        int quantity,
        int serializationVersion,
        int serverDataVersion,
        byte[] itemBytes,
        byte[] itemSha256,
        Instant createdAt,
        Instant expiresAt
) {
    public AuctionPreparedListing {
        Objects.requireNonNull(listingId, "listingId");
        Objects.requireNonNull(sellerId, "sellerId");
        Objects.requireNonNull(price, "price");
        Objects.requireNonNull(materialKey, "materialKey");
        Objects.requireNonNull(itemBytes, "itemBytes");
        Objects.requireNonNull(itemSha256, "itemSha256");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(expiresAt, "expiresAt");
        if (!price.isPositive() || materialKey.isBlank() || materialKey.length() > 128) {
            throw new IllegalArgumentException("Invalid auction listing identity.");
        }
        if (quantity < 1 || quantity > 99 || serializationVersion != 1
                || serverDataVersion < 1
                || itemBytes.length < 1 || itemSha256.length != 32
                || !expiresAt.isAfter(createdAt)) {
            throw new IllegalArgumentException("Invalid auction escrow payload.");
        }
        try {
            createdAt.toEpochMilli();
            expiresAt.toEpochMilli();
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException(
                    "Auction timestamps exceed the SQLite millisecond range.",
                    exception);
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

    public boolean payloadEquals(AuctionPreparedListing other) {
        return other != null
                && listingId.equals(other.listingId)
                && sellerId.equals(other.sellerId)
                && price.equals(other.price)
                && materialKey.equals(other.materialKey)
                && quantity == other.quantity
                && serializationVersion == other.serializationVersion
                && serverDataVersion == other.serverDataVersion
                && Arrays.equals(itemBytes, other.itemBytes)
                && Arrays.equals(itemSha256, other.itemSha256)
                && createdAt.equals(other.createdAt)
                && expiresAt.equals(other.expiresAt);
    }
}
