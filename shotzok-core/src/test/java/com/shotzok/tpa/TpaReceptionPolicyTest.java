package com.shotzok.tpa;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TpaReceptionPolicyTest {
    @Test
    void tpaAndTpaHereCanBeBlockedIndependently() {
        assertFalse(TpaReceptionPolicy.accepts(TpaType.TPA, false, true));
        assertTrue(TpaReceptionPolicy.accepts(TpaType.TPA_HERE, false, true));
        assertTrue(TpaReceptionPolicy.accepts(TpaType.TPA, true, false));
        assertFalse(TpaReceptionPolicy.accepts(TpaType.TPA_HERE, true, false));
    }
}
