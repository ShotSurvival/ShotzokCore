package com.shotzok.reports;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SubmissionIdsTest {
    @Test
    void createsReadableTypeAndDateId() {
        UUID random = UUID.fromString("abcdef12-0000-0000-0000-000000000000");
        String id = SubmissionIds.create(SubmissionType.BUG, Instant.parse("2026-07-16T12:00:00Z"), random);

        assertEquals("BUG-20260716-ABCDEF", id);
        assertTrue(id.length() < 30);
    }
}
