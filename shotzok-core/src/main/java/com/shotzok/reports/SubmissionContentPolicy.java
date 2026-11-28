package com.shotzok.reports;

final class SubmissionContentPolicy {
    private SubmissionContentPolicy() {
    }

    static boolean hasRequiredDetails(SubmissionType type, String details, int minimumCharacters) {
        if (type != SubmissionType.BUG) {
            return true;
        }
        String cleaned = details == null ? "" : details.trim();
        return cleaned.length() >= Math.max(1, minimumCharacters);
    }
}
