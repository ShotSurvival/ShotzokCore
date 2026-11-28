package com.shotzok.economy.auction;

import java.time.Duration;
import java.util.Objects;
import java.util.function.Predicate;

/** Resolved once when a listing is prepared; later rank changes do not alter its expiry. */
public record AuctionRankBenefits(String permission, Duration duration) {
    public static final AuctionRankBenefits DEFAULTS = new AuctionRankBenefits(
            "shotzokcore.auction.limit.rank", Duration.ofDays(7));

    public AuctionRankBenefits {
        Objects.requireNonNull(permission);
        Objects.requireNonNull(duration);
        if (permission.isBlank() || duration.isNegative() || duration.isZero()
                || duration.compareTo(Duration.ofDays(365)) > 0) {
            throw new IllegalArgumentException("Invalid auction rank benefits");
        }
    }

    public Duration resolve(Duration ordinary, Predicate<String> permissions) {
        // A rank perk never shortens the listing below the non-rank duration.
        return permissions.test(permission) && duration.compareTo(ordinary) > 0 ? duration : ordinary;
    }
}
