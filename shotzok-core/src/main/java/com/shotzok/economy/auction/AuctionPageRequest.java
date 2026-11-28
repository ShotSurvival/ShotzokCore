package com.shotzok.economy.auction;

import java.util.Objects;
import java.util.Optional;

public record AuctionPageRequest(
        AuctionListingSort sort,
        Optional<AuctionPageCursor> after,
        int limit
) {
    public AuctionPageRequest {
        Objects.requireNonNull(sort, "sort");
        after = Objects.requireNonNull(after, "after");
        if (limit < 1 || limit > 100) {
            throw new IllegalArgumentException("Auction page limit must be between 1 and 100.");
        }
    }

    public static AuctionPageRequest first(AuctionListingSort sort, int limit) {
        return new AuctionPageRequest(sort, Optional.empty(), limit);
    }

    public AuctionPageCursor cursorFor(AuctionListingSnapshot listing) {
        Objects.requireNonNull(listing, "listing");
        long primary = switch (sort) {
            case RECENTLY_LISTED -> listing.createdAt().toEpochMilli();
            case LOWEST_PRICE, HIGHEST_PRICE -> listing.price().cents();
        };
        return new AuctionPageCursor(primary, listing.sequence());
    }
}
