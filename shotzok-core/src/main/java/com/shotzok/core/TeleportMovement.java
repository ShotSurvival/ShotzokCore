package com.shotzok.core;

import org.bukkit.Location;
import org.bukkit.event.entity.EntityDamageEvent;

/**
 * The one warmup-cancel rule shared by homes, spawn, TPA/TPAHere and RTP.
 *
 * <p>Movement is measured from the original warmup position. Damage cancels
 * only when it really lands: every warmup damage listener is registered at
 * {@code MONITOR} with {@code ignoreCancelled = true}, and a hit whose final
 * damage is zero (a snowball, an egg, a hit absorbed by another plugin) does
 * not count. A copy of this rule at NORMAL priority used to let cancelled and
 * zero-damage hits interrupt TPA while homes and spawn ignored real damage.
 */
public final class TeleportMovement {
    private TeleportMovement() {
    }

    public static boolean hasMovedOneBlock(Location start, Location current) {
        if (start == null || current == null || start.getWorld() == null
                || current.getWorld() == null || !start.getWorld().equals(current.getWorld())) {
            return true;
        }
        double distanceSquared = start.distanceSquared(current);
        return !Double.isFinite(distanceSquared) || distanceSquared >= 1.0D;
    }

    /** True when this damage event should cancel a pending teleport warmup. */
    public static boolean damageCancelsWarmup(EntityDamageEvent event) {
        return event != null
                && damageCancelsWarmup(event.isCancelled(), event.getFinalDamage());
    }

    static boolean damageCancelsWarmup(boolean cancelled, double finalDamage) {
        return !cancelled && Double.isFinite(finalDamage) && finalDamage > 0.0D;
    }
}
