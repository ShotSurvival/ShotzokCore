package com.shotzok.settings;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class MobTargetingPolicyTest {
    @Test
    void blocksEveryMobTypeIncludingConditionallyAggressiveMobs() {
        assertTrue(MobTargetingPolicy.blocks(false, true, settings(false, true)));
    }

    @Test
    void allowsMobsWhenMobTargetingIsEnabled() {
        assertFalse(MobTargetingPolicy.blocks(false, true, settings(true, true)));
    }

    @Test
    void doesNotTreatNonMobEntitiesAsTargetingMobs() {
        assertFalse(MobTargetingPolicy.blocks(false, false, settings(false, true)));
    }

    @Test
    void phantomToggleCanBlockPhantomsSeparately() {
        assertTrue(MobTargetingPolicy.blocks(true, true, settings(true, false)));
    }

    private PlayerSettings settings(boolean mobTargeting, boolean phantomTargeting) {
        return new PlayerSettings(true, true, true, true, true, true, true, true, true, true, true, false, true, true, mobTargeting, phantomTargeting, false, false, false, true, true, true, true);
    }
}
