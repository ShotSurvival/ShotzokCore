package com.shotzok.reports;

import java.util.List;

record StoredSubmission(
        SubmissionRecord record,
        String status,
        String assignedTo,
        List<String> notes,
        long revision,
        List<String> history
) {
    StoredSubmission(SubmissionRecord record, String status, String assignedTo, List<String> notes) {
        this(record, status, assignedTo, notes, 0, List.of());
    }
}
