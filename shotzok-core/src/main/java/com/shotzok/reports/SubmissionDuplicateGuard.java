package com.shotzok.reports;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

final class SubmissionDuplicateGuard {
    private final Map<Key, Long> lastSubmission = new HashMap<>();

    boolean isDuplicate(UUID reporter, SubmissionType type, UUID target, String category, long now, long windowMillis) {
        lastSubmission.entrySet().removeIf(entry -> now - entry.getValue() > windowMillis);
        Long previous = lastSubmission.get(new Key(reporter, type, target, category));
        return previous != null && now - previous < windowMillis;
    }

    void record(UUID reporter, SubmissionType type, UUID target, String category, long now) {
        lastSubmission.put(new Key(reporter, type, target, category), now);
    }

    void clear() {
        lastSubmission.clear();
    }

    private record Key(UUID reporter, SubmissionType type, UUID target, String category) {
    }
}
