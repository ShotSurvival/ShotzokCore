package com.shotzok.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class RtpSafetyBoundsTest {
    @Test
    void enforcesConfiguredSurfaceMinimumAboveY64() {
        assertEquals(65, RtpSafetyBounds.minimumTeleportY(-64, -64, 65));
    }

    @Test
    void keepsHigherPortalMinimumWhenConfigured() {
        assertEquals(100, RtpSafetyBounds.minimumTeleportY(-64, 100, 65));
    }
}
