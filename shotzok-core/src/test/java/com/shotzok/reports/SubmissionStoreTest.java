package com.shotzok.reports;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SubmissionStoreTest {
    @TempDir Path temporary;

    @Test void discordMessageEvidenceSurvivesEditAndDuplicateOrRapidReportsAreRejected() {
        SubmissionStore store = new SubmissionStore(temporary.toFile());
        UUID reporter = UUID.randomUUID();
        Instant now = Instant.parse("2026-09-22T12:00:00Z");
        var message = new DiscordMessageEvidence("123456789012345678", "123456789012345679", "Author",
                "123456789012345670", "123456789012345671", "123456789012345672", "Saved excerpt");
        var first = new SubmissionRecord("RPT-discord-one", SubmissionType.REPORT, "discord-message", "Discord message",
                reporter, "Reporter", null, null, "Reason", message.jumpUrl(), "Discord", 0, 0, 0, now, message);
        assertEquals(first.id(), store.saveDiscord(first, 60));
        assertEquals(message, store.loadAll().getFirst().record().discordMessage());
        assertTrue(store.update(first.id(), "INVESTIGATING", "Staff", "Reviewing"));
        assertEquals(message, store.loadAll().getFirst().record().discordMessage());
        var duplicate = new SubmissionRecord("RPT-discord-two", SubmissionType.REPORT, "discord-message", "Discord message",
                reporter, "Reporter", null, null, "Reason", message.jumpUrl(), "Discord", 0, 0, 0, now.plusSeconds(120), message);
        assertEquals("duplicate-report", assertThrows(IllegalStateException.class, () -> store.saveDiscord(duplicate, 60)).getMessage());
        var nextMessage = new DiscordMessageEvidence(message.reporterDiscordId(), message.authorDiscordId(),
                message.authorName(), message.guildId(), message.channelId(), "123456789012345673", "Other excerpt");
        var tooSoon = new SubmissionRecord("RPT-discord-three", SubmissionType.REPORT, "discord-message", "Discord message",
                reporter, "Reporter", null, null, "Reason", nextMessage.jumpUrl(), "Discord", 0, 0, 0, now.plusSeconds(30), nextMessage);
        assertEquals("rate-limited", assertThrows(IllegalStateException.class, () -> store.saveDiscord(tooSoon, 60)).getMessage());
    }

    @Test void malformedStaffTypedIdIsAnUnknownReportNotAnException() {
        SubmissionStore store = new SubmissionStore(temporary.toFile());
        for (String bad : new String[] {"../escape", "has space", "", "x".repeat(101), "RPT-ok?"}) {
            org.junit.jupiter.api.Assertions.assertFalse(SubmissionStore.validId(bad), bad);
            org.junit.jupiter.api.Assertions.assertFalse(store.update(bad, "RESOLVED", "Staff", null), bad);
        }
        org.junit.jupiter.api.Assertions.assertFalse(store.update(null, -1, "RESOLVED", null, null, "audit"));
        assertTrue(SubmissionStore.validId("RPT-20260925-abc_1"));
        org.junit.jupiter.api.Assertions.assertFalse(store.update("RPT-missing", "RESOLVED", "Staff", null));
    }

    @Test void staleDiscordReviewCannotOverwriteNewerMinecraftAction() {
        SubmissionStore store = new SubmissionStore(temporary.toFile());
        var record = new SubmissionRecord("RPT-test", SubmissionType.REPORT, "other", "Other", UUID.randomUUID(), "Reporter",
                UUID.randomUUID(), "Target", "Details", "", "world", 1, 2, 3, Instant.now());
        assertTrue(store.save(record)); long revision = store.loadAll().getFirst().revision();
        assertTrue(store.update(record.id(), "INVESTIGATING", "FirstStaff", null));
        org.junit.jupiter.api.Assertions.assertFalse(store.update(record.id(), revision, "RESOLVED", "SecondStaff", null, "Discord"));
        var latest = store.loadAll().getFirst(); assertEquals("FirstStaff", latest.assignedTo()); assertEquals("INVESTIGATING", latest.status());
        assertTrue(store.update(record.id(), latest.revision(), "RESOLVED", null, "Reviewed", "SecondStaff [Discord=123]"));
        assertTrue(store.loadAll().getFirst().history().getLast().contains("Discord=123"));
    }

    @Test
    void savesLoadsAndUpdatesLocalSourceOfTruth() {
        SubmissionStore store = new SubmissionStore(temporary.toFile());
        SubmissionRecord record = new SubmissionRecord(
                "RPT-20260716-ABCDEF", SubmissionType.REPORT, "cheating", "Cheating",
                UUID.randomUUID(), "Reporter", UUID.randomUUID(), "Target", "Fly hacks", "https://evidence.test",
                "world", 1, 64, 2, Instant.parse("2026-07-16T12:00:00Z"));

        assertTrue(store.save(record));
        assertTrue(store.update(record.id(), "INVESTIGATING", "Mod", "Mod: checking"));
        StoredSubmission loaded = store.loadAll().getFirst();

        assertEquals(record, loaded.record());
        assertEquals("INVESTIGATING", loaded.status());
        assertEquals("Mod", loaded.assignedTo());
        assertEquals(1, loaded.notes().size());
    }
}
