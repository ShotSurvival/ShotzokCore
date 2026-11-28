package com.shotzok.bounty;

/** The reason a death settled — or did not settle — a bounty. */
public enum BountyPayoutCause {
    /** A valid recent player attacker other than the victim was credited. */
    KILLER(true),
    /**
     * No valid recent player attacker existed, so the owner's no-killer policy paid the dead
     * player. This covers environmental deaths, mobs, fall damage, lava, {@code /kill} and
     * ordinary suicide.
     */
    VICTIM_NO_KILLER(true),
    /** The attributed attacker was the victim, so the victim received their own bounty. */
    VICTIM_SELF(true),
    /** Self-claim is switched off, so the victim was not paid. */
    SELF_CLAIM_DISABLED(false),
    /** The attacker was an alternate account and alt claims are switched off. */
    ALT_CLAIM_DISABLED(false),
    /** No player attacker existed and the no-killer policy is switched off. */
    NO_KILLER(false),
    /**
     * The attacker was a vanished staff member. Nothing settles and nothing is broadcast, so
     * the hidden player is never named; the bounty stays on the victim.
     */
    VANISHED_KILLER(false);

    private final boolean pays;

    BountyPayoutCause(boolean pays) {
        this.pays = pays;
    }

    public boolean pays() {
        return pays;
    }
}
