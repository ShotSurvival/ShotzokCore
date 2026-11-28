package com.shotzok.afk;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Independent countdowns; one account never advances another account's reward. */
final class RewardTimer {
    private final Map<UUID, Integer> remaining = new HashMap<>();

    Tick advance(UUID account, int intervalSeconds) {
        int interval = Math.max(1, intervalSeconds);
        int seconds = remaining.getOrDefault(account, interval);
        boolean due = seconds <= 1;
        remaining.put(account, due ? interval : seconds - 1);
        return new Tick(seconds, due);
    }

    void retry(UUID account, int seconds) { remaining.put(account, Math.max(1, seconds)); }
    void remove(UUID account) { remaining.remove(account); }
    void clear() { remaining.clear(); }
    record Tick(int displayedSeconds, boolean payoutDue) { }
}
