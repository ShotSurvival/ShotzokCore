package com.shotzok.economy.auction;

import com.shotzok.core.ui.EconomyUiOrigin;
import java.util.Objects;

public record AuctionBrowseContext(
        String query,
        AuctionListingSort sort,
        int page,
        EconomyUiOrigin origin
) {
    public AuctionBrowseContext {
        query = Objects.requireNonNull(query, "query");
        Objects.requireNonNull(sort, "sort");
        Objects.requireNonNull(origin, "origin");
        if (page < 0) {
            throw new IllegalArgumentException("Auction page cannot be negative.");
        }
    }

    public AuctionBrowseContext(String query, AuctionListingSort sort, int page) {
        this(query, sort, page, EconomyUiOrigin.DIRECT);
    }

    public AuctionBrowseContext withPage(int value) {
        return new AuctionBrowseContext(query, sort, Math.max(0, value), origin);
    }

    public AuctionBrowseContext withSort(AuctionListingSort value) {
        return new AuctionBrowseContext(query, value, 0, origin);
    }

    public AuctionBrowseContext withQuery(String value) {
        return new AuctionBrowseContext(value, sort, 0, origin);
    }
}
