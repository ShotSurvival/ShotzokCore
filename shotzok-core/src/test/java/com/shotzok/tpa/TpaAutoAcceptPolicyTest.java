package com.shotzok.tpa;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class TpaAutoAcceptPolicyTest {
    @Test
    void autoAcceptsSafeDestinationWhenEnabled() {
        assertTrue(TpaAutoAcceptPolicy.shouldAccept(true, true, true));
    }

    @Test
    void unsafeDestinationFallsBackToManualRequest() {
        assertFalse(TpaAutoAcceptPolicy.shouldAccept(true, false, true));
    }

    @Test
    void disabledSettingNeverAutoAccepts() {
        assertFalse(TpaAutoAcceptPolicy.shouldAccept(false, true, true));
    }
}
