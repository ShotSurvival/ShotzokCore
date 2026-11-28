package com.shotzok.bounty;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Last-attacker attribution, including the knockback-into-the-void case. */
class BountyCombatTrackerTest {
    private static final UUID VICTIM = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID ATTACKER = UUID.fromString("00000000-0000-0000-0000-0000000000b2");
    private static final UUID OTHER = UUID.fromString("00000000-0000-0000-0000-0000000000c3");

    private final AtomicLong clock = new AtomicLong(1_000L);

    @Test
    @DisplayName("a direct hit credits the attacker")
    void directHitIsCredited() {
        BountyCombatTracker tracker = tracker(BountyPolicy.defaults());

        tracker.record(VICTIM, ATTACKER, BountyAttackKind.DIRECT);

        assertEquals(Optional.of(ATTACKER), tracker.attacker(VICTIM));
    }

    @Test
    @DisplayName("a projectile credits the shooter")
    void projectileIsCredited() {
        BountyCombatTracker tracker = tracker(BountyPolicy.defaults());

        tracker.record(VICTIM, ATTACKER, BountyAttackKind.PROJECTILE);

        assertEquals(Optional.of(ATTACKER), tracker.attacker(VICTIM));
    }

    @Test
    @DisplayName("a punch into the void still credits the attacker seconds later")
    void voidDeathCreditsTheRecentAttacker() {
        BountyCombatTracker tracker = tracker(BountyPolicy.defaults());
        tracker.record(VICTIM, ATTACKER, BountyAttackKind.DIRECT);

        // The victim falls for eight seconds and then dies to the void with no further hit.
        clock.addAndGet(Duration.ofSeconds(8).toMillis());

        assertEquals(Optional.of(ATTACKER), tracker.attacker(VICTIM));
    }

    @Test
    @DisplayName("an attacker outside the window is no longer credited")
    void expiredAttackerIsDropped() {
        BountyCombatTracker tracker = tracker(BountyPolicy.defaults());
        tracker.record(VICTIM, ATTACKER, BountyAttackKind.DIRECT);

        clock.addAndGet(Duration.ofSeconds(61).toMillis());

        assertTrue(tracker.attacker(VICTIM).isEmpty());
    }

    @Test
    @DisplayName("the window boundary is inclusive")
    void windowBoundaryIsInclusive() {
        BountyCombatTracker tracker = tracker(BountyPolicy.defaults());
        tracker.record(VICTIM, ATTACKER, BountyAttackKind.DIRECT);

        clock.addAndGet(Duration.ofSeconds(60).toMillis());

        assertEquals(Optional.of(ATTACKER), tracker.attacker(VICTIM));
    }

    @Test
    @DisplayName("with no recorded attacker there is nothing to credit")
    void environmentalDeathHasNoAttacker() {
        BountyCombatTracker tracker = tracker(BountyPolicy.defaults());

        assertTrue(tracker.attacker(VICTIM).isEmpty());
    }

    @Test
    @DisplayName("a self-hit never manufactures an attacker record")
    void selfHitIsIgnored() {
        BountyCombatTracker tracker = tracker(BountyPolicy.defaults());

        tracker.record(VICTIM, VICTIM, BountyAttackKind.DIRECT);

        assertTrue(tracker.attacker(VICTIM).isEmpty());
    }

    @Test
    @DisplayName("the most recent attacker replaces an earlier one")
    void mostRecentAttackerWins() {
        BountyCombatTracker tracker = tracker(BountyPolicy.defaults());
        tracker.record(VICTIM, OTHER, BountyAttackKind.DIRECT);
        clock.addAndGet(1_000L);

        tracker.record(VICTIM, ATTACKER, BountyAttackKind.DIRECT);

        assertEquals(Optional.of(ATTACKER), tracker.attacker(VICTIM));
    }

    @Test
    @DisplayName("disabled attribution kinds are never credited")
    void disabledKindsAreIgnored() {
        BountyPolicy policy = new BountyPolicy(
                true, true, true, Duration.ofSeconds(60), true, false, false);
        BountyCombatTracker tracker = tracker(policy);

        tracker.record(VICTIM, ATTACKER, BountyAttackKind.PROJECTILE);
        assertTrue(tracker.attacker(VICTIM).isEmpty());

        tracker.record(VICTIM, ATTACKER, BountyAttackKind.INDIRECT);
        assertTrue(tracker.attacker(VICTIM).isEmpty());

        tracker.record(VICTIM, ATTACKER, BountyAttackKind.DIRECT);
        assertEquals(Optional.of(ATTACKER), tracker.attacker(VICTIM));
    }

    @Test
    @DisplayName("clearing a victim forgets their attacker")
    void clearForgetsTheVictim() {
        BountyCombatTracker tracker = tracker(BountyPolicy.defaults());
        tracker.record(VICTIM, ATTACKER, BountyAttackKind.DIRECT);

        tracker.clear(VICTIM);

        assertTrue(tracker.attacker(VICTIM).isEmpty());
    }

    @Test
    @DisplayName("tracking stays bounded under a flood of victims")
    void trackingIsBounded() {
        BountyCombatTracker tracker = new BountyCombatTracker(
                BountyPolicy.defaults(), 8, clock::get);

        for (int index = 0; index < 200; index++) {
            tracker.record(UUID.randomUUID(), ATTACKER, BountyAttackKind.DIRECT);
            clock.addAndGet(1L);
        }

        assertTrue(tracker.tracked() <= 8);
        assertFalse(tracker.tracked() == 0);
    }

    private BountyCombatTracker tracker(BountyPolicy policy) {
        return new BountyCombatTracker(policy, 2_000, clock::get);
    }
}
