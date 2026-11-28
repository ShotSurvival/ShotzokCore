package com.shotzok.bounty;

import java.time.Duration;
import java.util.Objects;

/**
 * The owner's payout policy.
 *
 * <p>The shipped defaults are deliberate product decisions: a player may claim their own
 * bounty, alternate accounts may claim one another's bounties, and a death with no valid
 * recent player attacker pays the bounty to the dead player. None of these are treated as
 * abuse, so no IP, household, or alt-manager restriction is applied anywhere.</p>
 */
public record BountyPolicy(
        boolean allowSelfClaim,
        boolean allowAltClaims,
        boolean noKillerPaysVictim,
        Duration lastAttackerWindow,
        boolean creditDirectAttacks,
        boolean creditProjectileAttacks,
        boolean creditIndirectAttacks
) {
    private static final Duration MINIMUM_WINDOW = Duration.ofSeconds(1);
    private static final Duration MAXIMUM_WINDOW = Duration.ofMinutes(10);

    public BountyPolicy {
        Objects.requireNonNull(lastAttackerWindow, "lastAttackerWindow");
        if (lastAttackerWindow.compareTo(MINIMUM_WINDOW) < 0
                || lastAttackerWindow.compareTo(MAXIMUM_WINDOW) > 0) {
            throw new IllegalArgumentException(
                    "The bounty last-attacker window must be between 1 second and 10 minutes.");
        }
    }

    /** The owner defaults, used when a policy value is absent. */
    public static BountyPolicy defaults() {
        return new BountyPolicy(
                true,
                true,
                true,
                Duration.ofSeconds(60),
                true,
                true,
                true);
    }
}
