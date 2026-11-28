package com.shotzok.economy.worth;

import com.shotzok.economy.auction.AuctionButtonConfig;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

record WorthGuiConfig(
        String title,
        int searchSlot,
        int filterSlot,
        int previousSlot,
        int refreshSlot,
        int nextSlot,
        int sortSlot,
        boolean fillerEnabled,
        String searchNone,
        String priceLore,
        AuctionButtonConfig filler,
        AuctionButtonConfig search,
        AuctionButtonConfig filter,
        AuctionButtonConfig previous,
        AuctionButtonConfig refresh,
        AuctionButtonConfig next,
        AuctionButtonConfig sort,
        String searchPlaceholder,
        String selectedMark,
        String unselectedMark
) {
    /** Code-level defaults for optional presentation leaves absent from worth.yml. */
    static final String DEFAULT_SEARCH_PLACEHOLDER = "Type a search";
    static final String DEFAULT_SELECTED_MARK = "<green>●";
    static final String DEFAULT_UNSELECTED_MARK = "<dark_gray>○";

    WorthGuiConfig {
        Objects.requireNonNull(title, "title");
        Objects.requireNonNull(searchNone, "searchNone");
        Objects.requireNonNull(priceLore, "priceLore");
        Objects.requireNonNull(searchPlaceholder, "searchPlaceholder");
        Objects.requireNonNull(selectedMark, "selectedMark");
        Objects.requireNonNull(unselectedMark, "unselectedMark");
        for (Object value : List.of(filler, search, filter, previous, refresh, next, sort)) {
            Objects.requireNonNull(value, "worth button");
        }
        int[] slots = {searchSlot, filterSlot, previousSlot, refreshSlot, nextSlot, sortSlot};
        HashSet<Integer> unique = new HashSet<>();
        for (int slot : slots) {
            if (slot < 45 || slot > 53 || !unique.add(slot)) {
                throw new IllegalArgumentException(
                        "Worth control slots must be unique within slots 45-53.");
            }
        }
        if (title.isBlank() || priceLore.isBlank() || searchPlaceholder.isBlank()) {
            throw new IllegalArgumentException("Worth GUI text cannot be blank.");
        }
    }
}
