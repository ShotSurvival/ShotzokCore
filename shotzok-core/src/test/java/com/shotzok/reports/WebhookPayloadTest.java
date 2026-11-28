package com.shotzok.reports;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class WebhookPayloadTest {
    @Test void discordMessageReportIncludesSourceAndSavedExcerptInsteadOfFakeCoordinates() {
        var evidence = new DiscordMessageEvidence("123456789012345678", "123456789012345679", "Author",
                "123456789012345670", "123456789012345671", "123456789012345672", "Original message");
        var record = new SubmissionRecord("RPT-1", SubmissionType.REPORT, "discord-message", "Discord message",
                UUID.randomUUID(), "Reporter", null, null, "Harassment", evidence.jumpUrl(), "Discord", 0, 0, 0,
                Instant.EPOCH, evidence);
        String content = WebhookPayload.content(record);
        assertTrue(content.contains(evidence.jumpUrl()));
        assertTrue(content.contains("Original message"));
        assertFalse(content.contains("**Location:**"));
    }
    @Test
    void escapesJsonAndNeutralizesDiscordMentions() {
        SubmissionRecord record = new SubmissionRecord(
                "BUG-1", SubmissionType.BUG, "menu", "Menu", UUID.randomUUID(), "Reporter",
                null, null, "Broken \"menu\" @everyone", "https://example.test/a", "world", 0, 64, 0, Instant.EPOCH);

        String json = WebhookPayload.json(WebhookPayload.content(record));

        assertTrue(json.contains("\\\"menu\\\""));
        assertTrue(json.contains("@\u200Beveryone"));
        assertFalse(json.contains("@everyone"));
    }
}
