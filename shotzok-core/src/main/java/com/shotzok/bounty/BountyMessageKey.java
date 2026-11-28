package com.shotzok.bounty;

import com.shotzok.economy.auction.AuctionMessageDelivery;

/** Every player-facing Bounty message, with its yml path and per-key delivery fallback. */
public enum BountyMessageKey {
    PLAYER_ONLY("player-only", AuctionMessageDelivery.CHAT),
    NO_PERMISSION("no-permission", AuctionMessageDelivery.CHAT),
    UNAVAILABLE("unavailable", AuctionMessageDelivery.CHAT),
    USAGE("usage", AuctionMessageDelivery.CHAT),
    UNKNOWN_PLAYER("unknown-player", AuctionMessageDelivery.CHAT),
    AMBIGUOUS_PLAYER("ambiguous-player", AuctionMessageDelivery.CHAT),
    INVALID_AMOUNT("invalid-amount", AuctionMessageDelivery.CHAT),
    BELOW_MINIMUM("below-minimum", AuctionMessageDelivery.CHAT),
    ABOVE_MAXIMUM("above-maximum", AuctionMessageDelivery.CHAT),
    AGGREGATE_LIMIT("aggregate-limit", AuctionMessageDelivery.CHAT),
    INSUFFICIENT_FUNDS("insufficient-funds", AuctionMessageDelivery.CHAT),
    ADDED("added", AuctionMessageDelivery.CHAT),
    TARGET_NOTIFIED("target-notified", AuctionMessageDelivery.CHAT),
    BROADCAST("broadcast", AuctionMessageDelivery.CHAT),
    CLAIMED("claimed", AuctionMessageDelivery.CHAT),
    CLAIMED_OWN("claimed-own", AuctionMessageDelivery.CHAT),
    VICTIM_NOTIFIED("victim-notified", AuctionMessageDelivery.CHAT),
    PAYOUT_BROADCAST("payout-broadcast", AuctionMessageDelivery.CHAT),
    INVALID_SEARCH("invalid-search", AuctionMessageDelivery.CHAT),
    BUSY("busy", AuctionMessageDelivery.ACTION_BAR),
    ADD_CANCELLED("add-cancelled", AuctionMessageDelivery.ACTION_BAR),
    STORAGE_UNAVAILABLE("storage-unavailable", AuctionMessageDelivery.CHAT),
    OUTCOME_UNKNOWN("outcome-unknown", AuctionMessageDelivery.CHAT);

    private final String path;
    private final AuctionMessageDelivery fallback;

    BountyMessageKey(String path, AuctionMessageDelivery fallback) {
        this.path = path;
        this.fallback = fallback;
    }

    public String path() {
        return path;
    }

    public AuctionMessageDelivery fallback() {
        return fallback;
    }
}
