package com.shotzok.economy.auction;

import java.util.Map;
import java.util.Objects;
import java.util.Set;

record AuctionIndexedItem(
        String materialKey,
        int quantity,
        Set<String> searchTokens,
        Set<String> categories,
        Map<String, Integer> enchantments
) implements AuctionSearchTarget {
    AuctionIndexedItem {
        Objects.requireNonNull(materialKey, "materialKey");
        searchTokens = Set.copyOf(Objects.requireNonNull(searchTokens, "searchTokens"));
        categories = Set.copyOf(Objects.requireNonNull(categories, "categories"));
        enchantments = Map.copyOf(Objects.requireNonNull(enchantments, "enchantments"));
        if (quantity < 1) {
            throw new IllegalArgumentException("Indexed item quantity must be positive.");
        }
    }
}
