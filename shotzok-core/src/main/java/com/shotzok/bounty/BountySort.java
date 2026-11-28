package com.shotzok.bounty;

/** The single cycling sort control shown on the public Bounties GUI. */
public enum BountySort {
    HIGHEST_BOUNTY,
    LOWEST_BOUNTY,
    RECENTLY_ADDED,
    BY_NAME;

    public BountySort next() {
        return switch (this) {
            case HIGHEST_BOUNTY -> LOWEST_BOUNTY;
            case LOWEST_BOUNTY -> RECENTLY_ADDED;
            case RECENTLY_ADDED -> BY_NAME;
            case BY_NAME -> HIGHEST_BOUNTY;
        };
    }

    /** The lower-case placeholder token used to mark this option as selected. */
    public String token() {
        return "%" + name().toLowerCase(java.util.Locale.ROOT) + "%";
    }
}
