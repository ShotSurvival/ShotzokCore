package com.shotzok.discord;

import java.util.List;
import java.util.Map;

/** Immutable projection of a native report or cash case; never an independent case database. */
public record DiscordCase(String type, String id, long revision, String status,
                          Map<String, String> values, List<History> history) {
    public DiscordCase { values = Map.copyOf(values); history = List.copyOf(history); }
    public String key() { return type + ":" + id; }
    public boolean closed() { return List.of("RESOLVED", "REJECTED", "DISMISSED").contains(status); }
    public record History(long atMillis, String actor, String action, String detail) {}
}
