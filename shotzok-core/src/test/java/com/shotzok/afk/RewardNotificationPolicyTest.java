package com.shotzok.afk;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class RewardNotificationPolicyTest {
    @Test
    void passiveOnlyPayoutRespectsNotificationToggle() {
        assertTrue(RewardNotificationPolicy.shouldNotify(false, true));
        assertFalse(RewardNotificationPolicy.shouldNotify(false, false));
    }

    @Test
    void afkAreaPayoutAlwaysRemainsVisible() {
        assertTrue(RewardNotificationPolicy.shouldNotify(true, false));
    }
}
