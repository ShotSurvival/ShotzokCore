package com.shotzok.reports;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

final class SubmissionIds {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC);

    private SubmissionIds() {
    }

    static String create(SubmissionType type, Instant now, UUID random) {
        return type.idPrefix() + "-" + DATE.format(now) + "-"
                + random.toString().replace("-", "").substring(0, 6).toUpperCase(java.util.Locale.ROOT);
    }
}
