package com.shotzok.bounty;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * Remembers the most recent valid player attacker for each victim.
 *
 * <p>This is what makes knockback kills attributable: the tracker retains the attacker for a
 * configurable window, so a victim punched off an edge and dying seconds later to the void
 * still credits the player who pushed them. When the window has expired — or nothing player
 * caused the damage at all — there is no attacker, and the owner's policy pays the bounty to
 * the dead player.</p>
 *
 * <p>Not thread-safe by design: every mutation happens on the Paper main thread from combat
 * and death events. The map is bounded so a busy server cannot grow it without limit.</p>
 */
public final class BountyCombatTracker {
    private final Map<UUID, Attack> attacks = new HashMap<>();
    private final BountyPolicy policy;
    private final int maximumTracked;
    private final LongSupplier clockMillis;

    public BountyCombatTracker(BountyPolicy policy, int maximumTracked, LongSupplier clockMillis) {
        this.policy = Objects.requireNonNull(policy, "policy");
        this.clockMillis = Objects.requireNonNull(clockMillis, "clockMillis");
        if (maximumTracked < 1 || maximumTracked > 10_000) {
            throw new IllegalArgumentException("The tracked-attacker bound is invalid.");
        }
        this.maximumTracked = maximumTracked;
    }

    /**
     * Records a player-caused hit, replacing any earlier attacker for that victim.
     *
     * <p>A self-hit is ignored so a player cannot manufacture an attacker record for
     * themselves; a self-caused death is instead resolved by the no-killer policy, which
     * already pays the victim.</p>
     */
    public void record(UUID victimId, UUID attackerId, BountyAttackKind kind) {
        Objects.requireNonNull(victimId, "victimId");
        Objects.requireNonNull(attackerId, "attackerId");
        Objects.requireNonNull(kind, "kind");
        if (!credits(kind) || victimId.equals(attackerId)) {
            return;
        }
        long now = clockMillis.getAsLong();
        pruneExpired(now);
        if (!attacks.containsKey(victimId) && attacks.size() >= maximumTracked) {
            evictOldest();
        }
        attacks.put(victimId, new Attack(attackerId, now));
    }

    /** The attacker credited with this victim's death, if one is still inside the window. */
    public Optional<UUID> attacker(UUID victimId) {
        Objects.requireNonNull(victimId, "victimId");
        Attack attack = attacks.get(victimId);
        if (attack == null) {
            return Optional.empty();
        }
        if (expired(attack, clockMillis.getAsLong())) {
            attacks.remove(victimId);
            return Optional.empty();
        }
        return Optional.of(attack.attackerId());
    }

    /** Forgets a victim, called once their death has been resolved. */
    public void clear(UUID victimId) {
        attacks.remove(Objects.requireNonNull(victimId, "victimId"));
    }

    public void clearAll() {
        attacks.clear();
    }

    public int tracked() {
        return attacks.size();
    }

    private boolean credits(BountyAttackKind kind) {
        return switch (kind) {
            case DIRECT -> policy.creditDirectAttacks();
            case PROJECTILE -> policy.creditProjectileAttacks();
            case INDIRECT -> policy.creditIndirectAttacks();
        };
    }

    private boolean expired(Attack attack, long now) {
        return now - attack.atMillis() > policy.lastAttackerWindow().toMillis();
    }

    private void pruneExpired(long now) {
        Iterator<Map.Entry<UUID, Attack>> iterator = attacks.entrySet().iterator();
        while (iterator.hasNext()) {
            if (expired(iterator.next().getValue(), now)) {
                iterator.remove();
            }
        }
    }

    private void evictOldest() {
        UUID oldest = null;
        long oldestAt = Long.MAX_VALUE;
        for (Map.Entry<UUID, Attack> entry : attacks.entrySet()) {
            if (entry.getValue().atMillis() < oldestAt) {
                oldestAt = entry.getValue().atMillis();
                oldest = entry.getKey();
            }
        }
        if (oldest != null) {
            attacks.remove(oldest);
        }
    }

    private record Attack(UUID attackerId, long atMillis) {
    }
}
