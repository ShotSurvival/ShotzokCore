package com.shotzok.reports;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class SubmissionDuplicateGuardTest {
    @Test
    void blocksSameTargetAndCategoryOnlyDuringWindow() {
        SubmissionDuplicateGuard guard = new SubmissionDuplicateGuard();
        UUID reporter = UUID.randomUUID();
        UUID target = UUID.randomUUID();
        guard.record(reporter, SubmissionType.REPORT, target, "cheating", 1_000L);

        assertTrue(guard.isDuplicate(reporter, SubmissionType.REPORT, target, "cheating", 2_000L, 5_000L));
        assertFalse(guard.isDuplicate(reporter, SubmissionType.REPORT, target, "chat", 2_000L, 5_000L));
        assertFalse(guard.isDuplicate(reporter, SubmissionType.REPORT, target, "cheating", 6_001L, 5_000L));
    }
}
