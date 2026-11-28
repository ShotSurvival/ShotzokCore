package com.shotzok.bounty;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** The owner's exact payout attribution rules. */
class BountyPayoutResolverTest {
    private static final UUID VICTIM = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID KILLER = UUID.fromString("00000000-0000-0000-0000-0000000000b2");

    @Test
    @DisplayName("a valid player killer receives the complete bounty")
    void killerReceivesTheBounty() {
        BountyPayoutDecision decision = BountyPayoutResolver.resolve(
                VICTIM, Optional.of(KILLER), false, BountyPolicy.defaults());

        assertEquals(BountyPayoutCause.KILLER, decision.cause());
        assertEquals(Optional.of(KILLER), decision.recipientId());
        assertTrue(decision.pays());
    }

    @Test
    @DisplayName("with no player attacker the dead player receives their own bounty")
    void noKillerPaysTheVictim() {
        BountyPayoutDecision decision = BountyPayoutResolver.resolve(
                VICTIM, Optional.empty(), false, BountyPolicy.defaults());

        assertEquals(BountyPayoutCause.VICTIM_NO_KILLER, decision.cause());
        assertEquals(Optional.of(VICTIM), decision.recipientId());
    }

    @Test
    @DisplayName("an attributed killer equal to the victim pays the victim")
    void killerEqualToVictimPaysTheVictim() {
        BountyPayoutDecision decision = BountyPayoutResolver.resolve(
                VICTIM, Optional.of(VICTIM), false, BountyPolicy.defaults());

        assertEquals(BountyPayoutCause.VICTIM_SELF, decision.cause());
        assertEquals(Optional.of(VICTIM), decision.recipientId());
    }

    @Test
    @DisplayName("alternate accounts may claim one another's bounties by default")
    void altClaimsAreAllowedByDefault() {
        BountyPayoutDecision decision = BountyPayoutResolver.resolve(
                VICTIM, Optional.of(KILLER), true, BountyPolicy.defaults());

        assertEquals(BountyPayoutCause.KILLER, decision.cause());
        assertEquals(Optional.of(KILLER), decision.recipientId());
    }

    @Test
    @DisplayName("alt claims can be switched off without touching any other rule")
    void altClaimsCanBeDisabled() {
        BountyPolicy policy = policy(true, false, true);

        BountyPayoutDecision decision = BountyPayoutResolver.resolve(
                VICTIM, Optional.of(KILLER), true, policy);

        assertEquals(BountyPayoutCause.ALT_CLAIM_DISABLED, decision.cause());
        assertFalse(decision.pays());
        assertTrue(decision.recipientId().isEmpty());
    }

    @Test
    @DisplayName("self-claim off refuses to pay the victim")
    void selfClaimCanBeDisabled() {
        BountyPolicy policy = policy(false, true, true);

        assertEquals(
                BountyPayoutCause.SELF_CLAIM_DISABLED,
                BountyPayoutResolver.resolve(
                        VICTIM, Optional.empty(), false, policy).cause());
        assertEquals(
                BountyPayoutCause.SELF_CLAIM_DISABLED,
                BountyPayoutResolver.resolve(
                        VICTIM, Optional.of(VICTIM), false, policy).cause());
    }

    @Test
    @DisplayName("the no-killer policy off leaves an unattributed death unpaid")
    void noKillerPolicyCanBeDisabled() {
        BountyPolicy policy = policy(true, true, false);

        BountyPayoutDecision decision = BountyPayoutResolver.resolve(
                VICTIM, Optional.empty(), false, policy);

        assertEquals(BountyPayoutCause.NO_KILLER, decision.cause());
        assertFalse(decision.pays());
    }

    @Test
    @DisplayName("a killer is still paid when the no-killer policy is off")
    void killerIsUnaffectedByTheNoKillerPolicy() {
        BountyPayoutDecision decision = BountyPayoutResolver.resolve(
                VICTIM, Optional.of(KILLER), false, policy(true, true, false));

        assertEquals(BountyPayoutCause.KILLER, decision.cause());
    }

    @Test
    @DisplayName("a vanished killer settles nothing and the bounty stays on the victim")
    void vanishedKillerIsNeverPaid() {
        BountyPayoutDecision decision = BountyPayoutResolver.resolve(
                VICTIM, Optional.of(KILLER), false, true, BountyPolicy.defaults());

        assertEquals(BountyPayoutCause.VANISHED_KILLER, decision.cause());
        assertEquals(Optional.empty(), decision.recipientId());
        assertFalse(decision.pays());
    }

    @Test
    @DisplayName("the vanished flag never changes a death without a separate killer")
    void vanishedFlagOnlyConcernsASeparateKiller() {
        assertEquals(BountyPayoutCause.VICTIM_NO_KILLER, BountyPayoutResolver.resolve(
                VICTIM, Optional.empty(), false, true, BountyPolicy.defaults()).cause());
        assertEquals(BountyPayoutCause.VICTIM_SELF, BountyPayoutResolver.resolve(
                VICTIM, Optional.of(VICTIM), false, true, BountyPolicy.defaults()).cause());
    }

    @Test
    @DisplayName("every shared attacker kind maps to the bounty kind it credits")
    void sharedAttackerKindsMapOneToOne() {
        assertEquals(BountyAttackKind.DIRECT,
                ShotzokBountyModule.attackKind(com.shotzok.core.PlayerAttackers.Kind.DIRECT));
        assertEquals(BountyAttackKind.PROJECTILE,
                ShotzokBountyModule.attackKind(com.shotzok.core.PlayerAttackers.Kind.PROJECTILE));
        assertEquals(BountyAttackKind.INDIRECT,
                ShotzokBountyModule.attackKind(com.shotzok.core.PlayerAttackers.Kind.INDIRECT));
    }

    @Test
    @DisplayName("the shipped defaults are the owner's decisions")
    void shippedDefaults() {
        BountyPolicy defaults = BountyPolicy.defaults();

        assertTrue(defaults.allowSelfClaim());
        assertTrue(defaults.allowAltClaims());
        assertTrue(defaults.noKillerPaysVictim());
        assertEquals(Duration.ofSeconds(60), defaults.lastAttackerWindow());
        assertTrue(defaults.creditDirectAttacks());
        assertTrue(defaults.creditProjectileAttacks());
        assertTrue(defaults.creditIndirectAttacks());
    }

    private static BountyPolicy policy(
            boolean selfClaim,
            boolean altClaims,
            boolean noKillerPaysVictim
    ) {
        return new BountyPolicy(
                selfClaim, altClaims, noKillerPaysVictim,
                Duration.ofSeconds(60), true, true, true);
    }
}
