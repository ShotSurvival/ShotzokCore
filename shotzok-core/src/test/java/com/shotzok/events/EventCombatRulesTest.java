package com.shotzok.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class EventCombatRulesTest {
    @Test
    void borderNeverShrinksBelowConfiguredMinimum() {
        assertEquals(75D, EventCombatRules.nextBorderRadius(100D, 25D, 25D));
        assertEquals(25D, EventCombatRules.nextBorderRadius(30D, 25D, 25D));
        assertEquals(25D, EventCombatRules.nextBorderRadius(25D, 25D, 25D));
    }

    @Test
    void reconnectGracePreventsPrematureWinnerSelection() {
        assertFalse(EventCombatRules.shouldFinish(3, 1, false));
        assertFalse(EventCombatRules.shouldFinish(1, 1, true));
        assertTrue(EventCombatRules.shouldFinish(1, 1, false));
        assertTrue(EventCombatRules.shouldFinish(0, 1, true));
    }

    @Test
    void winnersAreRankedByHealthThenStableUuid() {
        UUID low = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID tiedFirst = UUID.fromString("00000000-0000-0000-0000-000000000002");
        UUID tiedSecond = UUID.fromString("00000000-0000-0000-0000-000000000003");
        Map<UUID, Double> health = Map.of(low, 4D, tiedFirst, 18D, tiedSecond, 18D);

        assertEquals(
                List.of(tiedFirst, tiedSecond, low),
                EventCombatRules.rankWinners(health.keySet(), health::get));
    }
}
