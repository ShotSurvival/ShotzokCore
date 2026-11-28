package com.shotzok.economy.auction;

import java.util.Objects;

public record AuctionPurchaseGuiConfig(
        String title,
        int previewSlot,
        int infoSlot,
        int confirmSlot,
        int cancelSlot,
        AuctionButtonConfig info,
        AuctionButtonConfig confirm,
        AuctionButtonConfig cancel
) {
    public AuctionPurchaseGuiConfig {
        Objects.requireNonNull(title, "title");
        Objects.requireNonNull(info, "info");
        Objects.requireNonNull(confirm, "confirm");
        Objects.requireNonNull(cancel, "cancel");
        java.util.Set<Integer> slots = java.util.Set.of(
                previewSlot, infoSlot, confirmSlot, cancelSlot);
        if (slots.size() != 4 || slots.stream().anyMatch(slot -> slot < 0 || slot >= 27)
                || title.isBlank()) {
            throw new IllegalArgumentException("Invalid purchase confirmation layout.");
        }
    }
}
