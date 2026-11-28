package com.shotzok.reports;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SubmissionContentPolicyTest {
    @Test
    void emptyAndWhitespaceOnlyBugsAreRejected() {
        assertFalse(SubmissionContentPolicy.hasRequiredDetails(SubmissionType.BUG, "", 3));
        assertFalse(SubmissionContentPolicy.hasRequiredDetails(SubmissionType.BUG, "   \n ", 3));
    }

    @Test
    void bugNeedsConfiguredMinimumDescription() {
        assertFalse(SubmissionContentPolicy.hasRequiredDetails(SubmissionType.BUG, "no", 3));
        assertTrue(SubmissionContentPolicy.hasRequiredDetails(SubmissionType.BUG, "Menu broke", 3));
    }

    @Test
    void PlayerReportCanStillUseCategoryWithoutDetails() {
        assertTrue(SubmissionContentPolicy.hasRequiredDetails(SubmissionType.REPORT, "", 3));
    }
}
