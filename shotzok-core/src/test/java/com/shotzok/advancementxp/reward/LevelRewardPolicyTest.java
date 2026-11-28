package com.shotzok.advancementxp.reward;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class LevelRewardPolicyTest {
    @Test
    void normalRewardRequiresPassingItsLevel() {
        assertFalse(LevelRewardPolicy.isUnlocked(5, 5, 100));
        assertTrue(LevelRewardPolicy.isUnlocked(6, 5, 100));
    }

    @Test
    void maximumLevelRewardUnlocksAtTheLevelCap() {
        assertFalse(LevelRewardPolicy.isUnlocked(99, 100, 100));
        assertTrue(LevelRewardPolicy.isUnlocked(100, 100, 100));
    }
}
