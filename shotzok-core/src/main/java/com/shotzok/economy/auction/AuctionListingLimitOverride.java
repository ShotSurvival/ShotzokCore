package com.shotzok.economy.auction;

import java.util.Objects;

public record AuctionListingLimitOverride(
        String id,
        String permission,
        int maximumActiveListings
) {
    public AuctionListingLimitOverride {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(permission, "permission");
        if (!id.matches("[a-z0-9_-]{1,32}")
                || !permission.matches("[a-z0-9._-]{1,128}")
                || maximumActiveListings < 1
                || maximumActiveListings > 10_000) {
            throw new IllegalArgumentException("Invalid auction listing-limit override.");
        }
    }
}
