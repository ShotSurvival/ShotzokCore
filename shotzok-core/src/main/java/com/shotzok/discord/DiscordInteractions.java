package com.shotzok.discord;

import java.time.Clock;
import java.util.*;

/** Bounded, actor-bound, expiring UI state; consume financial confirmations before any async work. */
final class DiscordInteractions {
    private final Clock clock;
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private final Map<String, Long> limits = new LinkedHashMap<>();
    DiscordInteractions() { this(Clock.systemUTC()); }
    DiscordInteractions(Clock clock) { this.clock = clock; }
    synchronized boolean allow(String identity, long intervalMillis) {
        long now = clock.millis();
        limits.entrySet().removeIf(entry -> entry.getValue() <= now);
        if (limits.containsKey(identity) || limits.size() >= 4096) return false;
        limits.put(identity, now + intervalMillis); return true;
    }
    static final int GLOBAL_CAP = 2048;
    /**
     * Live tokens one actor may hold. Without it a handful of accounts paging
     * quickly could fill the global cap and lock staff out of their pages. The
     * actor's own oldest token is retired instead of refusing the new one, so
     * a busy user keeps working and only their stalest button reports expired.
     */
    static final int PER_ACTOR_CAP = 32;
    synchronized String put(String owner, Object value, int seconds) {
        entries.entrySet().removeIf(entry -> entry.getValue().expires <= clock.millis());
        List<String> owned = entries.entrySet().stream()
                .filter(entry -> entry.getValue().owner.equals(owner)).map(Map.Entry::getKey).toList();
        for (int i = 0; i <= owned.size() - PER_ACTOR_CAP; i++) entries.remove(owned.get(i));
        if (entries.size() >= GLOBAL_CAP) throw new IllegalStateException("rate-limited");
        String token = UUID.randomUUID().toString();
        entries.put(token, new Entry(owner, value, clock.millis() + seconds * 1000L)); return token;
    }
    synchronized <T> T get(String token, String owner, Class<T> type, boolean consume) {
        Entry entry = entries.get(token);
        if (entry == null || entry.expires <= clock.millis()) { entries.remove(token); throw new IllegalStateException("expired"); }
        if (!entry.owner.equals(owner) || !type.isInstance(entry.value)) throw new IllegalStateException("no-permission");
        if (consume) entries.remove(token);
        return type.cast(entry.value);
    }
    synchronized void clear() { entries.clear(); limits.clear(); }
    private record Entry(String owner, Object value, long expires) {}
}
