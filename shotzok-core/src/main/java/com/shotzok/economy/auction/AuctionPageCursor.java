package com.shotzok.economy.auction;

public record AuctionPageCursor(long primaryValue, long listingSequence) {
    public AuctionPageCursor {
        if (primaryValue < 0L || listingSequence < 1L) {
            throw new IllegalArgumentException("Invalid auction page cursor.");
        }
    }
}
