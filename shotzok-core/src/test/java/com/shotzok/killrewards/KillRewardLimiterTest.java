package com.shotzok.killrewards;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class KillRewardLimiterTest {
    private static final long MINUTE = 60_000L;
    private static final long HOUR = 60L * MINUTE;
    private static final long DAY = 24L * HOUR;

    @Test
    void firstKillIsEligible() {
        KillRewardLimiter limiter = new KillRewardLimiter();
        assertEquals(KillRewardLimiter.Eligibility.ELIGIBLE,
                limiter.eligibility(UUID.randomUUID(), UUID.randomUUID(), DAY, HOUR, DAY, 2));
    }

    @Test
    void repeatedVictimIsBlockedDuringCooldown() {
        KillRewardLimiter limiter = new KillRewardLimiter();
        UUID killer = UUID.randomUUID();
        UUID victim = UUID.randomUUID();
        limiter.record(killer, victim, DAY);
        assertEquals(KillRewardLimiter.Eligibility.COOLDOWN,
                limiter.eligibility(killer, victim, DAY + 30L * MINUTE, HOUR, DAY, 2));
    }

    @Test
    void sameVictimHitsWindowLimitAfterTwoRewards() {
        KillRewardLimiter limiter = new KillRewardLimiter();
        UUID killer = UUID.randomUUID();
        UUID victim = UUID.randomUUID();
        limiter.record(killer, victim, DAY);
        limiter.record(killer, victim, DAY + 2L * HOUR);
        assertEquals(KillRewardLimiter.Eligibility.WINDOW_LIMIT,
                limiter.eligibility(killer, victim, DAY + 3L * HOUR, HOUR, DAY, 2));
    }

    @Test
    void expiredRewardsDoNotBlockNewKill() {
        KillRewardLimiter limiter = new KillRewardLimiter();
        UUID killer = UUID.randomUUID();
        UUID victim = UUID.randomUUID();
        limiter.restore(killer, victim, List.of(HOUR), DAY + 2L * HOUR, DAY);
        assertEquals(KillRewardLimiter.Eligibility.ELIGIBLE,
                limiter.eligibility(killer, victim, DAY + 2L * HOUR, HOUR, DAY, 2));
    }

    @Test
    void failedRewardCanRollBackItsReservation() {
        KillRewardLimiter limiter = new KillRewardLimiter();
        UUID killer = UUID.randomUUID();
        UUID victim = UUID.randomUUID();
        limiter.record(killer, victim, DAY);

        assertTrue(limiter.removeLast(killer, victim, DAY));
        assertEquals(KillRewardLimiter.Eligibility.ELIGIBLE,
                limiter.eligibility(killer, victim, DAY + MINUTE, HOUR, DAY, 2));
    }

}
