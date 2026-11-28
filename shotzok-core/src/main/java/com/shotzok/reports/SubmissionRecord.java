package com.shotzok.reports;

import java.time.Instant;
import java.util.UUID;

record SubmissionRecord(
        String id,
        SubmissionType type,
        String categoryId,
        String categoryName,
        UUID reporterId,
        String reporterName,
        UUID targetId,
        String targetName,
        String details,
        String evidence,
        String world,
        int x,
        int y,
        int z,
        Instant submittedAt,
        DiscordMessageEvidence discordMessage
) {
    SubmissionRecord(String id, SubmissionType type, String categoryId, String categoryName,
                     UUID reporterId, String reporterName, UUID targetId, String targetName,
                     String details, String evidence, String world, int x, int y, int z,
                     Instant submittedAt) {
        this(id, type, categoryId, categoryName, reporterId, reporterName, targetId,
                targetName, details, evidence, world, x, y, z, submittedAt, null);
    }
}
