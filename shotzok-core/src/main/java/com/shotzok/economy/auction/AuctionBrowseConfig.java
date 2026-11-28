package com.shotzok.economy.auction;

import com.shotzok.core.ui.GuiSlot;
import java.util.List;
import java.util.Objects;

public record AuctionBrowseConfig(
        String title,
        int searchSlot,
        int filterSlot,
        int previousSlot,
        int refreshSlot,
        int nextSlot,
        int yoursSlot,
        int sellSlot,
        AuctionListingSort defaultSort,
        AuctionListingDisplayConfig listingDisplay,
        boolean fillerEnabled,
        String searchNone,
        AuctionButtonConfig filler,
        AuctionButtonConfig search,
        AuctionButtonConfig filter,
        AuctionButtonConfig previous,
        AuctionButtonConfig refresh,
        AuctionButtonConfig next,
        AuctionButtonConfig yours,
        AuctionButtonConfig sell
) {
    public AuctionBrowseConfig {
        Objects.requireNonNull(title, "title");
        Objects.requireNonNull(defaultSort, "defaultSort");
        Objects.requireNonNull(listingDisplay, "listingDisplay");
        Objects.requireNonNull(searchNone, "searchNone");
        for (Object value : List.of(filler, search, filter, previous, refresh, next, yours, sell)) {
            Objects.requireNonNull(value, "browse button");
        }
        // A slot of GuiSlot.DISABLED hides that control; the rest must stay
        // unique inside row 6.
        GuiSlot.validateControlRow(
                45, 53,
                "Browse control slots collide or leave row 6.",
                searchSlot, filterSlot, previousSlot, refreshSlot,
                nextSlot, yoursSlot, sellSlot);
        if (title.isBlank() || searchNone.isBlank()) {
            throw new IllegalArgumentException("Browse title is blank.");
        }
    }
}
