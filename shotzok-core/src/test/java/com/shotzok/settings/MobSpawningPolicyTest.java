package com.shotzok.settings;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import org.junit.jupiter.api.Test;

class MobSpawningPolicyTest {
    private static final Set<String> BLOCKED_REASONS = Set.of("NATURAL", "PATROL", "REINFORCEMENTS");

    @Test
    void blocksNaturalHostileSpawnsWhenDisabled() {
        assertTrue(MobSpawningPolicy.blocks(false, true, "NATURAL", BLOCKED_REASONS));
    }

    @Test
    void allowsNaturalSpawnsWhenEnabled() {
        assertFalse(MobSpawningPolicy.blocks(true, true, "NATURAL", BLOCKED_REASONS));
    }

    @Test
    void allowsPassiveMobSpawns() {
        assertFalse(MobSpawningPolicy.blocks(false, false, "NATURAL", BLOCKED_REASONS));
    }

    @Test
    void leavesSpawnersEggsAndCustomSpawnsAlone() {
        assertFalse(MobSpawningPolicy.blocks(false, true, "SPAWNER", BLOCKED_REASONS));
        assertFalse(MobSpawningPolicy.blocks(false, true, "SPAWNER_EGG", BLOCKED_REASONS));
        assertFalse(MobSpawningPolicy.blocks(false, true, "CUSTOM", BLOCKED_REASONS));
    }
}
