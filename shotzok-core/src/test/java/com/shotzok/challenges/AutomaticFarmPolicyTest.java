package com.shotzok.challenges;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AutomaticFarmPolicyTest {
    @Test
    void currentFreshProductionCanBeCredited() {
        long now = 10_000L;
        AutomaticFarmIdentity identity = new AutomaticFarmIdentity("day-1", "farming_bamboo", UUID.randomUUID(), 9_000L);

        assertTrue(AutomaticFarmPolicy.canCredit(identity, "day-1", "farming_bamboo", now, 2_000L));
    }

    @Test
    void oldBatchWrongChallengeExpiredAndFutureItemsAreRejected() {
        long now = 10_000L;
        UUID id = UUID.randomUUID();

        assertFalse(AutomaticFarmPolicy.canCredit(new AutomaticFarmIdentity("day-0", "farming_bamboo", id, 9_000L), "day-1", "farming_bamboo", now, 2_000L));
        assertFalse(AutomaticFarmPolicy.canCredit(new AutomaticFarmIdentity("day-1", "farming_wheat", id, 9_000L), "day-1", "farming_bamboo", now, 2_000L));
        assertFalse(AutomaticFarmPolicy.canCredit(new AutomaticFarmIdentity("day-1", "farming_bamboo", id, 7_000L), "day-1", "farming_bamboo", now, 2_000L));
        assertFalse(AutomaticFarmPolicy.canCredit(new AutomaticFarmIdentity("day-1", "farming_bamboo", id, 11_000L), "day-1", "farming_bamboo", now, 2_000L));
    }

    @Test
    void entityAndStackIdentityMustMatch() {
        AutomaticFarmIdentity identity = new AutomaticFarmIdentity("day-1", "farming_carrots", UUID.randomUUID(), 1L);

        assertSame(identity, AutomaticFarmPolicy.verified(identity, identity));
        assertTrue(AutomaticFarmPolicy.verified(identity, new AutomaticFarmIdentity("day-1", "farming_carrots", UUID.randomUUID(), 1L)) == null);
    }

    @Test
    void oversizedStacksCannotExceedOneProductionYield() {
        assertEquals(1, AutomaticFarmPolicy.creditAmount(64, 1));
        assertEquals(5, AutomaticFarmPolicy.creditAmount(64, 5));
        assertEquals(3, AutomaticFarmPolicy.creditAmount(3, 5));
    }

    @Test
    void givesEveryEligibleSharedOwnerTheFullAmount() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        UUID offline = UUID.randomUUID();

        Map<UUID, Integer> credits = AutomaticFarmPolicy.sharedCredits(
                Set.of(first, second, offline),
                Set.of(first, second),
                5);

        assertEquals(Map.of(first, 5, second, 5), credits);
    }

    @Test
    void doesNotCreditTheBreakingOwnerTwice() {
        UUID breaker = UUID.randomUUID();
        UUID sharedOwner = UUID.randomUUID();

        Map<UUID, Integer> credits = AutomaticFarmPolicy.sharedCredits(
                Set.of(breaker, sharedOwner),
                Set.of(breaker, sharedOwner),
                1,
                breaker);

        assertEquals(Map.of(sharedOwner, 1), credits);
    }
}
