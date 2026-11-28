package com.shotzok.reports;

import java.io.File;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.bukkit.configuration.file.YamlConfiguration;

final class SubmissionStore {
    private final File folder;
    /**
     * Serializes Discord duplicate/cooldown checks with their durable save. It is
     * deliberately not the store monitor: the check scans every report file, and
     * holding the monitor for that scan would stall main-thread saves and updates.
     */
    private final Object discordSubmissionLock = new Object();

    SubmissionStore(File folder) {
        this.folder = folder;
    }

    synchronized boolean save(SubmissionRecord record) {
        File destination = new File(folder, safeId(record.id()) + ".yml");
        if (destination.exists()) return false;
        if (!folder.exists() && !folder.mkdirs()) {
            return false;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("id", record.id());
        yaml.set("type", record.type().configKey());
        yaml.set("status", "OPEN");
        yaml.set("category.id", record.categoryId());
        yaml.set("category.name", record.categoryName());
        yaml.set("reporter.uuid", record.reporterId().toString());
        yaml.set("reporter.name", record.reporterName());
        if (record.targetId() != null) {
            yaml.set("target.uuid", record.targetId().toString());
            yaml.set("target.name", record.targetName());
        }
        yaml.set("details", record.details());
        yaml.set("evidence", record.evidence());
        yaml.set("location.world", record.world());
        yaml.set("location.x", record.x());
        yaml.set("location.y", record.y());
        yaml.set("location.z", record.z());
        yaml.set("submitted-at", record.submittedAt().toString());
        if (record.discordMessage() != null) {
            DiscordMessageEvidence message = record.discordMessage();
            yaml.set("discord-message.reporter-id", message.reporterDiscordId());
            yaml.set("discord-message.author-id", message.authorDiscordId());
            yaml.set("discord-message.author-name", message.authorName());
            yaml.set("discord-message.guild-id", message.guildId());
            yaml.set("discord-message.channel-id", message.channelId());
            yaml.set("discord-message.message-id", message.messageId());
            yaml.set("discord-message.excerpt", message.excerpt());
        }
        yaml.set("revision", 1L);
        try {
            writeAtomically(yaml, destination);
            return true;
        } catch (IOException exception) {
            return false;
        }
    }

    /** Serialize duplicate and cooldown checks with the durable save. */
    String saveDiscord(SubmissionRecord record, int cooldownSeconds) {
        DiscordMessageEvidence message = record.discordMessage();
        if (message == null) throw new IllegalArgumentException("Missing Discord message");
        synchronized (discordSubmissionLock) {
            for (StoredSubmission previous : loadAll()) {
                DiscordMessageEvidence existing = previous.record().discordMessage();
                if (existing != null && existing.reporterDiscordId().equals(message.reporterDiscordId())
                        && existing.messageId().equals(message.messageId())) throw new IllegalStateException("duplicate-report");
                if (previous.record().reporterId().equals(record.reporterId())
                        && previous.record().submittedAt().plusSeconds(cooldownSeconds).isAfter(record.submittedAt()))
                    throw new IllegalStateException("rate-limited");
            }
            if (!save(record)) throw new IllegalStateException("unavailable");
            return record.id();
        }
    }

    List<StoredSubmission> loadAll() {
        File[] files = folder.listFiles((ignored, name) -> name.endsWith(".yml"));
        if (files == null) return List.of();
        List<StoredSubmission> submissions = new ArrayList<>();
        for (File file : files) {
            StoredSubmission loaded = load(file);
            if (loaded != null) submissions.add(loaded);
        }
        submissions.sort(Comparator.comparing(
                (StoredSubmission submission) -> submission.record().submittedAt()).reversed());
        return submissions;
    }

    synchronized boolean update(String id, String status, String assignedTo, String note) {
        return update(id, -1, status, assignedTo, note, "Minecraft staff update");
    }

    synchronized boolean update(String id, long expectedRevision, String status, String assignedTo, String note, String audit) {
        if (!validId(id)) return false;
        File file = new File(folder, safeId(id) + ".yml");
        if (!file.isFile()) return false;
        YamlConfiguration yaml;
        try { yaml = com.shotzok.core.StrictYamlConfigLoader.load(file.toPath()).yaml(); }
        catch (IOException failure) { return false; }
        long revision = yaml.getLong("revision", 0);
        if (expectedRevision >= 0 && revision != expectedRevision) return false;
        if (status != null && !List.of("OPEN", "INVESTIGATING", "RESOLVED", "REJECTED").contains(status)) return false;
        if (status != null) yaml.set("status", status);
        if (assignedTo != null) yaml.set("assigned-to", assignedTo);
        if (note != null && !note.isBlank()) {
            List<String> notes = new ArrayList<>(yaml.getStringList("notes"));
            notes.add(note);
            yaml.set("notes", notes);
        }
        yaml.set("revision", Math.addExact(revision, 1));
        List<String> history = new ArrayList<>(yaml.getStringList("history"));
        history.add(Instant.now() + " " + audit);
        yaml.set("history", history);
        try {
            writeAtomically(yaml, file);
            return true;
        } catch (IOException exception) {
            return false;
        }
    }

    private StoredSubmission load(File file) {
        try {
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
            SubmissionType type = "bug".equalsIgnoreCase(yaml.getString("type"))
                    ? SubmissionType.BUG : SubmissionType.REPORT;
            String targetUuid = yaml.getString("target.uuid");
            SubmissionRecord record = new SubmissionRecord(
                    yaml.getString("id", file.getName().replace(".yml", "")),
                    type,
                    yaml.getString("category.id", "other"),
                    yaml.getString("category.name", "Other"),
                    UUID.fromString(yaml.getString("reporter.uuid")),
                    yaml.getString("reporter.name", "Unknown"),
                    targetUuid == null ? null : UUID.fromString(targetUuid),
                    yaml.getString("target.name"),
                    yaml.getString("details", ""),
                    yaml.getString("evidence", ""),
                    yaml.getString("location.world", "unknown"),
                    yaml.getInt("location.x"), yaml.getInt("location.y"), yaml.getInt("location.z"),
                    Instant.parse(yaml.getString("submitted-at")),
                    yaml.isConfigurationSection("discord-message") ? new DiscordMessageEvidence(
                            yaml.getString("discord-message.reporter-id", ""),
                            yaml.getString("discord-message.author-id", ""),
                            yaml.getString("discord-message.author-name", ""),
                            yaml.getString("discord-message.guild-id", ""),
                            yaml.getString("discord-message.channel-id", ""),
                            yaml.getString("discord-message.message-id", ""),
                            yaml.getString("discord-message.excerpt", "")) : null);
            return new StoredSubmission(
                    record,
                    yaml.getString("status", "OPEN"),
                    yaml.getString("assigned-to", "Unassigned"),
                    List.copyOf(yaml.getStringList("notes")),
                    yaml.getLong("revision", 0), List.copyOf(yaml.getStringList("history")));
        } catch (RuntimeException exception) {
            return null;
        }
    }

    /** Staff type report IDs by hand; a malformed one is simply an unknown report. */
    static boolean validId(String id) {
        return id != null && id.matches("[A-Za-z0-9_-]{1,100}");
    }

    private String safeId(String id) {
        if (!validId(id)) throw new IllegalArgumentException("Invalid report ID");
        return id;
    }

    private static void writeAtomically(YamlConfiguration yaml, File file) throws IOException {
        java.nio.file.Path temp = java.nio.file.Files.createTempFile(file.toPath().getParent(), ".report-", ".tmp");
        try {
            byte[] bytes = yaml.saveToString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
            try (var channel = java.nio.channels.FileChannel.open(temp, java.nio.file.StandardOpenOption.WRITE)) {
                var buffer = java.nio.ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            java.nio.file.Files.move(temp, file.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } finally { java.nio.file.Files.deleteIfExists(temp); }
    }
}
