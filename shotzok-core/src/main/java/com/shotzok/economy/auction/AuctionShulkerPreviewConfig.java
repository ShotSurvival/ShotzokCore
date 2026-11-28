package com.shotzok.economy.auction;

import java.util.Objects;

record AuctionShulkerPreviewConfig(
        String title,
        int backSlot,
        boolean fillerEnabled,
        AuctionButtonConfig filler,
        AuctionButtonConfig back
) {
    AuctionShulkerPreviewConfig {
        Objects.requireNonNull(title, "title");
        Objects.requireNonNull(filler, "filler");
        Objects.requireNonNull(back, "back");
        if (title.isBlank() || backSlot < 27 || backSlot > 35) {
            throw new IllegalArgumentException("Invalid shulker preview configuration.");
        }
    }
}
