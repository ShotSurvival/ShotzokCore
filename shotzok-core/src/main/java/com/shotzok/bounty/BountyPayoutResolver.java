package com.shotzok.bounty;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Decides who a death pays. Pure and total, so the owner's rules are testable in isolation.
 *
 * <p>The attribution order is exactly:</p>
 * <ol>
 *   <li>a valid recent player attacker other than the victim receives the full bounty;</li>
 *   <li>otherwise, if the attributed attacker is the victim, the victim receives it;</li>
 *   <li>otherwise, with no valid player attacker at all, the owner's no-killer policy pays
 *       the dead player.</li>
 * </ol>
 *
 * <p>There are no assists and no split payouts: exactly one recipient receives the complete
 * bounty, with no tax and no fee.</p>
 */
public final class BountyPayoutResolver {
    private BountyPayoutResolver() {
    }

    /**
     * @param attackerId  the last valid player attacker inside the configured window
     * @param attackerIsAlt whether the attacker is a known alternate account of the victim.
     *     No account-linking source is wired by owner decision, so callers pass {@code false}
     *     and alternate accounts may freely claim one another's bounties.
     */
    public static BountyPayoutDecision resolve(
            UUID victimId,
            Optional<UUID> attackerId,
            boolean attackerIsAlt,
            BountyPolicy policy
    ) {
        return resolve(victimId, attackerId, attackerIsAlt, false, policy);
    }

    /**
     * @param attackerVanished whether the attacker is a vanished staff member at the moment
     *     of death. Such a kill settles nothing: paying would name the hidden staff member in
     *     the payout broadcast, and paying the victim instead would let a staff member clear
     *     someone's bounty for them. The bounty stays active for a later death.
     */
    public static BountyPayoutDecision resolve(
            UUID victimId,
            Optional<UUID> attackerId,
            boolean attackerIsAlt,
            boolean attackerVanished,
            BountyPolicy policy
    ) {
        Objects.requireNonNull(victimId, "victimId");
        Objects.requireNonNull(attackerId, "attackerId");
        Objects.requireNonNull(policy, "policy");

        if (attackerId.isPresent() && !attackerId.get().equals(victimId)) {
            if (attackerVanished) {
                return BountyPayoutDecision.skip(BountyPayoutCause.VANISHED_KILLER);
            }
            if (attackerIsAlt && !policy.allowAltClaims()) {
                return BountyPayoutDecision.skip(BountyPayoutCause.ALT_CLAIM_DISABLED);
            }
            return BountyPayoutDecision.pay(attackerId.get(), BountyPayoutCause.KILLER);
        }

        // Either nothing player-caused the death, or the attacker was the victim. Both pay
        // the dead player under the owner's shipped policy.
        BountyPayoutCause cause = attackerId.isPresent()
                ? BountyPayoutCause.VICTIM_SELF
                : BountyPayoutCause.VICTIM_NO_KILLER;
        if (!policy.allowSelfClaim()) {
            return BountyPayoutDecision.skip(BountyPayoutCause.SELF_CLAIM_DISABLED);
        }
        if (cause == BountyPayoutCause.VICTIM_NO_KILLER && !policy.noKillerPaysVictim()) {
            return BountyPayoutDecision.skip(BountyPayoutCause.NO_KILLER);
        }
        return BountyPayoutDecision.pay(victimId, cause);
    }
}
