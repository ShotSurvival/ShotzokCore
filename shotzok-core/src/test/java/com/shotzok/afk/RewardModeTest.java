package com.shotzok.afk;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class RewardModeTest {
    @Test
    void rankOnlyUnlocksRewardsOutsideTheAfkArea() {
        assertEquals(RewardMode.AFK_NORMAL, RewardMode.forPlayer(true, false));
        assertEquals(RewardMode.AFK_NORMAL, RewardMode.forPlayer(true, true));
        assertEquals(RewardMode.PASSIVE_RANKED, RewardMode.forPlayer(false, true));
        assertEquals(RewardMode.NONE, RewardMode.forPlayer(false, false));
    }
}
