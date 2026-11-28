package com.shotzok.economy.auction;

enum AuctionYoursFilter {
    ACTIVE,
    HISTORY,
    CLAIMABLE;

    AuctionYoursFilter next() {
        return switch (this) {
            case ACTIVE -> HISTORY;
            case HISTORY -> CLAIMABLE;
            case CLAIMABLE -> ACTIVE;
        };
    }
}
