package com.shotzok.challenges;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ChallengePlayerDataTest {
    @Test
    void storesOnlyOnePinnedChallenge() {
        ChallengePlayerData data = data("2026-07-18");

        data.setPinnedChallengeId("farming_carrots");
        assertTrue(data.isPinned("farming_carrots"));

        data.setPinnedChallengeId("mob_zombies");
        assertFalse(data.isPinned("farming_carrots"));
        assertTrue(data.isPinned("mob_zombies"));
        assertEquals("mob_zombies", data.pinnedChallengeId());
    }

    @Test
    void sameCycleKeepsPinAndDailyResetClearsIt() {
        ChallengePlayerData data = data("2026-07-18");
        data.setPinnedChallengeId("mining_stone");

        assertFalse(data.ensureCycle("2026-07-18"));
        assertEquals("mining_stone", data.pinnedChallengeId());

        assertTrue(data.ensureCycle("2026-07-19"));
        assertEquals("", data.pinnedChallengeId());
        assertFalse(data.isPinned("mining_stone"));
    }

    @Test
    void blankAndNullPinsAreNormalized() {
        ChallengePlayerData data = data("2026-07-18");

        data.setPinnedChallengeId("  farming_wheat  ");
        assertEquals("farming_wheat", data.pinnedChallengeId());

        data.setPinnedChallengeId(null);
        assertEquals("", data.pinnedChallengeId());
    }

    private ChallengePlayerData data(String cycle) {
        return new ChallengePlayerData(
                UUID.randomUUID(),
                "C8SyntheticPlayer",
                cycle,
                "",
                Map.of(),
                Map.of());
    }
}
