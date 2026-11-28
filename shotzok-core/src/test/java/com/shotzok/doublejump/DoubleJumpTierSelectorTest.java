package com.shotzok.doublejump;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

class DoubleJumpTierSelectorTest {
    @Test
    void highestMatchingRankWinsBeforeDefault() {
        DoubleJumpTier rank = new DoubleJumpTier("rank", "rank.jump", 100, 1.55, 0.70);
        DoubleJumpTier base = new DoubleJumpTier("default", "", 0, 1.10, 0.65);

        assertEquals(rank, DoubleJumpTierSelector.select(List.of(rank, base), "rank.jump"::equals));
        assertEquals(base, DoubleJumpTierSelector.select(List.of(rank, base), permission -> false));
    }
}
