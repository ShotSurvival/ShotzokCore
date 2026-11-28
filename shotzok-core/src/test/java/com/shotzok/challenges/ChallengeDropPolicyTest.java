package com.shotzok.challenges;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class ChallengeDropPolicyTest {
    @Test
    void requiresMatchingEntityAndStackIdentity() {
        UUID owner = UUID.randomUUID();
        ChallengeDropPolicy.Identity trusted = new ChallengeDropPolicy.Identity("day-1", "farming_carrot", owner);
        ChallengeDropPolicy.Identity altered = new ChallengeDropPolicy.Identity("day-1", "farming_carrot", UUID.randomUUID());

        assertSame(trusted, ChallengeDropPolicy.verified(trusted, trusted));
        assertNull(ChallengeDropPolicy.verified(trusted, altered));
        assertNull(ChallengeDropPolicy.verified(null, trusted));
    }

    @Test
    void onlyOwnerCurrentCycleAndActiveChallengeReceiveProgress() {
        UUID owner = UUID.randomUUID();
        ChallengeDropPolicy.Identity identity = new ChallengeDropPolicy.Identity("day-1", "farming_carrot", owner);

        assertTrue(ChallengeDropPolicy.canCredit(identity, owner, "day-1", "farming_carrot"));
        assertFalse(ChallengeDropPolicy.canCredit(identity, UUID.randomUUID(), "day-1", "farming_carrot"));
        assertFalse(ChallengeDropPolicy.canCredit(identity, owner, "day-2", "farming_carrot"));
        assertFalse(ChallengeDropPolicy.canCredit(identity, owner, "day-1", "farming_wheat"));
    }
}
