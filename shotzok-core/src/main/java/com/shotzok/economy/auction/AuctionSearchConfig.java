package com.shotzok.economy.auction;

import java.util.Map;
import java.util.Objects;

public record AuctionSearchConfig(
        String title,
        int maximumQueryLength,
        int maximumTokens,
        int maximumIndexedListings,
        int rebuildBatchSize,
        Map<String, String> aliases,
        AuctionButtonConfig input
) {
    public AuctionSearchConfig {
        Objects.requireNonNull(title, "title");
        aliases = Map.copyOf(Objects.requireNonNull(aliases, "aliases"));
        Objects.requireNonNull(input, "input");
        if (title.isBlank()
                || maximumQueryLength < 1 || maximumQueryLength > 256
                || maximumTokens < 1 || maximumTokens > 32
                || maximumIndexedListings < 45 || maximumIndexedListings > 100_000
                || rebuildBatchSize < 1 || rebuildBatchSize > 100
                || aliases.isEmpty()) {
            throw new IllegalArgumentException("Invalid auction search configuration.");
        }
    }
}
