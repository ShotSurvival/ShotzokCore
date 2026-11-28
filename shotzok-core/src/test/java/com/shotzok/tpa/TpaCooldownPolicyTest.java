package com.shotzok.tpa;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

class TpaCooldownPolicyTest {
    @Test
    void usesDefaultWithoutRankPermissions() {
        assertEquals(30, TpaCooldownPolicy.shortest(30, List.of()));
    }

    @Test
    void selectsShortestPermittedRankCooldown() {
        assertEquals(5, TpaCooldownPolicy.shortest(30, List.of(10, 5, 20)));
    }

    @Test
    void neverReturnsNegativeCooldown() {
        assertEquals(0, TpaCooldownPolicy.shortest(30, List.of(-5)));
    }
}
