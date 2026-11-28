package com.shotzok.tpa;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class TpaRequestTest {
    @Test
    void requestExpiresAtItsDeadline() {
        TpaRequest request = new TpaRequest(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), TpaType.TPA, 5_000L);

        assertFalse(request.expired(4_999L));
        assertTrue(request.expired(5_000L));
    }
}
