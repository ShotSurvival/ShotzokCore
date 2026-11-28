package com.shotzok.afk;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class AfkAreaTest {
    @Test
    void selectionBoundsAreInclusive() {
        AfkArea area = new AfkArea("spawn", "world", 10, 60, 20, 15, 70, 25);

        assertTrue(area.contains("world", 10, 60, 20));
        assertTrue(area.contains("world", 15, 70, 25));
        assertFalse(area.contains("world", 16, 70, 25));
    }

    @Test
    void coordinatesAreNormalizedAndWorldMustMatch() {
        AfkArea area = new AfkArea("spawn", "world", 15, 70, 25, 10, 60, 20);

        assertTrue(area.contains("world", 10, 60, 20));
        assertFalse(area.contains("world_nether", 10, 60, 20));
    }
}
