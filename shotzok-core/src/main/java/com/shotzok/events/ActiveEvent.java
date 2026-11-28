package com.shotzok.events;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import java.util.Map;
import java.util.HashMap;

final class ActiveEvent {
    private final EventPreset preset;
    private final String worldName;
    private final long createdAtMillis;
    private final Set<UUID> participants = new LinkedHashSet<>();
    private final Map<UUID, Integer> kills = new HashMap<>();
    private EventPhase phase;
    private long joinEndsAtMillis;

    ActiveEvent(EventPreset preset, String worldName, EventPhase phase, long createdAtMillis, long joinEndsAtMillis) {
        this.preset = preset.copy();
        this.worldName = worldName;
        this.phase = phase;
        this.createdAtMillis = createdAtMillis;
        this.joinEndsAtMillis = joinEndsAtMillis;
    }

    EventPreset preset() { return preset.copy(); }
    String worldName() { return worldName; }
    EventPhase phase() { return phase; }
    void setPhase(EventPhase phase) { this.phase = phase; }
    long createdAtMillis() { return createdAtMillis; }
    long joinEndsAtMillis() { return joinEndsAtMillis; }
    void setJoinEndsAtMillis(long value) { this.joinEndsAtMillis = value; }
    Set<UUID> participants() { return Set.copyOf(participants); }
    boolean addParticipant(UUID uuid) { kills.putIfAbsent(uuid, 0); return participants.add(uuid); }
    int kills(UUID uuid) { return kills.getOrDefault(uuid, 0); }
    boolean wasParticipant(UUID uuid) { return kills.containsKey(uuid); }
    int recordKill(UUID uuid) { return kills.merge(uuid, 1, Integer::sum); }
    boolean removeParticipant(UUID uuid) { return participants.remove(uuid); }
    boolean isParticipant(UUID uuid) { return participants.contains(uuid); }
    int participantCount() { return participants.size(); }
}
