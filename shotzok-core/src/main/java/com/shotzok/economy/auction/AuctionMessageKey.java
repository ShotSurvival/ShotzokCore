package com.shotzok.economy.auction;

public enum AuctionMessageKey {
    PLAYER_ONLY("player-only", AuctionMessageDelivery.CHAT),
    NO_PERMISSION("no-permission", AuctionMessageDelivery.CHAT),
    BACKEND_DISABLED("backend-disabled", AuctionMessageDelivery.CHAT),
    INVALID_USAGE("invalid-usage", AuctionMessageDelivery.CHAT),
    INVALID_PRICE("invalid-price", AuctionMessageDelivery.CHAT),
    INVALID_ITEM("invalid-item", AuctionMessageDelivery.CHAT),
    LIMIT_REACHED("limit-reached", AuctionMessageDelivery.CHAT),
    /**
     * Shown instead of {@link #LIMIT_REACHED} when the player already holds a
     * permission-based listing limit above the base one. Upselling a rank to
     * somebody who already bought it is wrong, so they are simply told the
     * slots are full.
     */
    LIMIT_REACHED_UPGRADED(
            "limit-reached-upgraded", AuctionMessageDelivery.CHAT),
    PREPARING("preparing", AuctionMessageDelivery.ACTION_BAR),
    LISTED("listed", AuctionMessageDelivery.ACTION_BAR),
    RETAINED("retained", AuctionMessageDelivery.CHAT),
    STORAGE_UNAVAILABLE("storage-unavailable", AuctionMessageDelivery.CHAT),
    LOADING("loading", AuctionMessageDelivery.ACTION_BAR),
    INVALID_SEARCH("invalid-search", AuctionMessageDelivery.CHAT),
    LISTING_UNAVAILABLE("listing-unavailable", AuctionMessageDelivery.ACTION_BAR),
    FULL_INVENTORY("full-inventory", AuctionMessageDelivery.CHAT),
    OWN_LISTING("own-listing", AuctionMessageDelivery.CHAT),
    INSUFFICIENT_FUNDS("insufficient-funds", AuctionMessageDelivery.CHAT),
    PURCHASE_PREPARING("purchase-preparing", AuctionMessageDelivery.ACTION_BAR),
    PURCHASED("purchased", AuctionMessageDelivery.ACTION_BAR),
    PURCHASE_UNCERTAIN("purchase-uncertain", AuctionMessageDelivery.CHAT),
    CANCELLED("cancelled", AuctionMessageDelivery.ACTION_BAR),
    CLAIMED("claimed", AuctionMessageDelivery.ACTION_BAR),
    SOLD_NOTIFICATION("sold-notification", AuctionMessageDelivery.CHAT);

    private final String path;
    private final AuctionMessageDelivery fallback;

    AuctionMessageKey(String path, AuctionMessageDelivery fallback) {
        this.path = path;
        this.fallback = fallback;
    }

    String path() {
        return path;
    }

    AuctionMessageDelivery fallback() {
        return fallback;
    }
}
