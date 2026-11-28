package com.shotzok.economy.auction;

/** Suppresses inventory updates when all rendered listing text is unchanged. */
final class AuctionListingRenderState {
    private AuctionItemPresentation.ListingDisplay previous;

    boolean update(AuctionItemPresentation.ListingDisplay current) {
        if (current.equals(previous)) {
            return false;
        }
        previous = current;
        return true;
    }
}
