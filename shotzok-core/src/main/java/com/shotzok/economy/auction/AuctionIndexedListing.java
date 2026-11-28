package com.shotzok.economy.auction;

import com.shotzok.economy.money.MoneyAmount;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

public record AuctionIndexedListing(
        UUID listingId,
        int revision,
        UUID sellerId,
        MoneyAmount price,
        long sequence,
        Instant createdAt,
        String materialKey,
        int quantity,
        Set<String> searchTokens,
        Set<String> categories,
        Map<String, Integer> enchantments,
        java.util.List<AuctionIndexedItem> containedItems
) implements AuctionSearchTarget {
    public AuctionIndexedListing {
        Objects.requireNonNull(listingId, "listingId");
        Objects.requireNonNull(sellerId, "sellerId");
        Objects.requireNonNull(price, "price");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(materialKey, "materialKey");
        searchTokens = Set.copyOf(Objects.requireNonNull(searchTokens, "searchTokens"));
        categories = Set.copyOf(Objects.requireNonNull(categories, "categories"));
        enchantments = Map.copyOf(Objects.requireNonNull(enchantments, "enchantments"));
        containedItems = java.util.List.copyOf(
                Objects.requireNonNull(containedItems, "containedItems"));
        if (revision < 0 || sequence < 1 || quantity < 1 || !price.isPositive()) {
            throw new IllegalArgumentException("Invalid auction index row.");
        }
    }
}
