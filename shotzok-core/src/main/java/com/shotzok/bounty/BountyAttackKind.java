package com.shotzok.bounty;

/** How a player attacker reached their victim. */
public enum BountyAttackKind {
    /** The attacker damaged the victim directly, including melee. */
    DIRECT,
    /** The attacker's projectile damaged the victim. */
    PROJECTILE,
    /**
     * The attacker caused damage through an intermediate source such as an explosion or a
     * tamed pet. Knockback into the void arrives as the absence of further damage, so it is
     * attributed by the retained last attacker rather than by a distinct kind.
     */
    INDIRECT
}
