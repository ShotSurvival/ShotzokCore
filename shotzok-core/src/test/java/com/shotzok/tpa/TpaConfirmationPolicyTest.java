package com.shotzok.tpa;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TpaConfirmationPolicyTest {
    @Test
    void unsafeDestinationForcesDisabledConfirmation() {
        assertTrue(TpaConfirmationPolicy.shouldOpen(false, false, true));
    }

    @Test
    void safeDestinationCanSkipDisabledConfirmation() {
        assertFalse(TpaConfirmationPolicy.shouldOpen(false, true, true));
    }

    @Test
    void enabledConfirmationAlwaysOpens() {
        assertTrue(TpaConfirmationPolicy.shouldOpen(true, true, true));
        assertTrue(TpaConfirmationPolicy.shouldOpen(true, false, true));
    }
}
