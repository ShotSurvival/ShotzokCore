package com.shotzok.economy.auction;

import java.util.List;
import java.util.Objects;

public record AuctionYoursConfig(
        String title,
        int filterSlot,
        int refreshSlot,
        int previousSlot,
        int nextSlot,
        boolean fillerEnabled,
        AuctionButtonConfig filler,
        AuctionButtonConfig filter,
        AuctionButtonConfig refresh,
        AuctionButtonConfig previous,
        AuctionButtonConfig next
) {
    public AuctionYoursConfig {
        Objects.requireNonNull(title, "title");
        for (Object value : List.of(
                filler, filter, refresh, previous, next)) {
            Objects.requireNonNull(value, "yours button");
        }
        int[] slots = {filterSlot, refreshSlot, previousSlot, nextSlot};
        java.util.Set<Integer> unique = new java.util.HashSet<>();
        for (int slot : slots) {
            if (slot < 45 || slot > 53 || !unique.add(slot)) {
                throw new IllegalArgumentException("Yours control slots collide or leave row 6.");
            }
        }
        if (title.isBlank()) {
            throw new IllegalArgumentException("Yours title is blank.");
        }
    }
}
