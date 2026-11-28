package com.shotzok.tpa;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TpaDestinationSafetyTest {
    @Test
    void clearSupportedDestinationWithAnExitIsSafe() {
        TpaDestinationSafety.Result result = classify(false, false, false, false, true, true, true);

        assertTrue(result.safe());
    }

    @Test
    void detectsLavaWaterAirVoidBlockedAndOneByOneCells() {
        assertUnsafe("lava", classify(true, false, false, false, true, true, true));
        assertUnsafe("water", classify(false, true, false, false, true, true, true));
        assertUnsafe("blocked", classify(false, false, false, true, true, true, true));
        assertUnsafe("air", classify(false, false, false, false, false, true, true));
        assertUnsafe("void", classify(false, false, false, false, false, false, true));
        assertUnsafe("cramped", classify(false, false, false, false, true, true, false));
    }

    @Test
    void dangerousFloorIsUnsafe() {
        assertUnsafe("hazard", classify(false, false, true, false, true, true, true));
    }

    private TpaDestinationSafety.Result classify(
            boolean lava,
            boolean water,
            boolean hazard,
            boolean blocked,
            boolean supported,
            boolean supportBelow,
            boolean exit
    ) {
        return TpaDestinationSafety.classify(new TpaDestinationSafety.Snapshot(
                lava, water, hazard, blocked, supported, supportBelow, exit));
    }

    private void assertUnsafe(String reason, TpaDestinationSafety.Result result) {
        assertFalse(result.safe());
        assertEquals(reason, result.reasonKey());
    }
}
