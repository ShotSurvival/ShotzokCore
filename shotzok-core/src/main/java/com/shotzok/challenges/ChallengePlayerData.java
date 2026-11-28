package com.shotzok.challenges;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

final class ChallengePlayerData {
    private final UUID uuid;
    private String name;
    private String cycleId;
    private String pinnedChallengeId;
    private final Map<String, Long> progress;
    private final Map<String, Long> completions;

    ChallengePlayerData(
            UUID uuid,
            String name,
            String cycleId,
            String pinnedChallengeId,
            Map<String, Long> progress,
            Map<String, Long> completions) {
        this.uuid = uuid;
        this.name = name == null ? "" : name;
        this.cycleId = cycleId == null ? "" : cycleId;
        this.pinnedChallengeId = normalizePin(pinnedChallengeId);
        this.progress = new HashMap<>(progress);
        this.completions = new HashMap<>(completions);
    }

    UUID uuid() {
        return uuid;
    }

    String name() {
        return name;
    }

    void setName(String name) {
        if (name != null && !name.isBlank()) {
            this.name = name;
        }
    }

    String cycleId() {
        return cycleId;
    }

    boolean ensureCycle(String currentCycle) {
        if (currentCycle.equals(cycleId)) {
            return false;
        }
        cycleId = currentCycle;
        pinnedChallengeId = "";
        progress.clear();
        completions.clear();
        return true;
    }

    String pinnedChallengeId() {
        return pinnedChallengeId;
    }

    boolean isPinned(String id) {
        return id != null && !id.isBlank() && pinnedChallengeId.equals(id);
    }

    void setPinnedChallengeId(String id) {
        pinnedChallengeId = normalizePin(id);
    }

    long progress(String id) {
        return Math.max(0L, progress.getOrDefault(id, 0L));
    }

    void setProgress(String id, long value) {
        progress.put(id, Math.max(0L, value));
    }

    long completions(String id) {
        return Math.max(0L, completions.getOrDefault(id, 0L));
    }

    void addCompletions(String id, long amount) {
        completions.put(id, Math.max(0L, completions(id) + Math.max(0L, amount)));
    }

    void setCompletions(String id, long value) {
        completions.put(id, Math.max(0L, value));
    }

    Map<String, Long> progressSnapshot() {
        return Map.copyOf(progress);
    }

    Map<String, Long> completionsSnapshot() {
        return Map.copyOf(completions);
    }

    private static String normalizePin(String id) {
        return id == null ? "" : id.trim();
    }
}
