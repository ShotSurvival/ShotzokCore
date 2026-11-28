package com.shotzok.core;

import java.util.Optional;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.entity.Tameable;

/**
 * The one rule for which player, if any, is behind a damaging entity.
 *
 * <p>Vanish's Combat gate and Bounty kill attribution both need to know "which player
 * caused this". Each used to carry its own copy: vanish recognised only direct hits and
 * projectiles, so a vanished staff member's TNT, lingering cloud or tamed pet still hurt
 * players while Bounties credited all of them. Both now call this, so a source added here
 * is blocked and credited together.</p>
 *
 * <p>Recognised, in order: the player themselves, a projectile's shooter (arrows, tridents,
 * thrown potions, fireworks and the like), a primed TNT's igniter, an area effect cloud's
 * source, and a tamed animal's online owner.</p>
 */
public final class PlayerAttackers {
    private PlayerAttackers() {
    }

    /** How the player reached the victim. */
    public enum Kind {
        /** The player damaged the victim directly, including melee. */
        DIRECT,
        /** The player's projectile damaged the victim. */
        PROJECTILE,
        /** Damage through an intermediate source: TNT, a lingering cloud or a tamed pet. */
        INDIRECT
    }

    public record Attacker(Player player, Kind kind) {
    }

    /** The player behind {@code damager}, or empty when no player caused it. */
    public static Optional<Attacker> resolve(Entity damager) {
        if (damager instanceof Player direct) {
            return Optional.of(new Attacker(direct, Kind.DIRECT));
        }
        if (damager instanceof Projectile projectile
                && projectile.getShooter() instanceof Player shooter) {
            return Optional.of(new Attacker(shooter, Kind.PROJECTILE));
        }
        if (damager instanceof TNTPrimed primed && primed.getSource() instanceof Player source) {
            return Optional.of(new Attacker(source, Kind.INDIRECT));
        }
        if (damager instanceof AreaEffectCloud cloud && cloud.getSource() instanceof Player source) {
            return Optional.of(new Attacker(source, Kind.INDIRECT));
        }
        if (damager instanceof Tameable tameable && tameable.getOwner() instanceof Player owner) {
            return Optional.of(new Attacker(owner, Kind.INDIRECT));
        }
        return Optional.empty();
    }

    /** Shorthand for {@link #resolve(Entity)} when only the player matters. */
    public static Player player(Entity damager) {
        return resolve(damager).map(Attacker::player).orElse(null);
    }
}
