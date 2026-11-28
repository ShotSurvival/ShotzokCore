package com.shotzok.killrewards;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

final class KillRewardLimiter {
    enum Eligibility {
        ELIGIBLE,
        COOLDOWN,
        WINDOW_LIMIT
    }

    record Pair(UUID killer, UUID victim) {
    }

    private final Map<Pair, ArrayDeque<Long>> history = new HashMap<>();

    Eligibility eligibility(UUID killer, UUID victim, long now, long cooldownMillis, long windowMillis, int maxRewards) {
        Pair pair = new Pair(killer, victim);
        ArrayDeque<Long> timestamps = history.computeIfAbsent(pair, ignored -> new ArrayDeque<>());
        prune(timestamps, now, windowMillis);
        if (timestamps.isEmpty()) {
            history.remove(pair);
            return Eligibility.ELIGIBLE;
        }
        if (timestamps.size() >= Math.max(1, maxRewards)) {
            return Eligibility.WINDOW_LIMIT;
        }
        Long last = timestamps.peekLast();
        return last != null && now - last < Math.max(0L, cooldownMillis) ? Eligibility.COOLDOWN : Eligibility.ELIGIBLE;
    }

    void record(UUID killer, UUID victim, long timestamp) {
        history.computeIfAbsent(new Pair(killer, victim), ignored -> new ArrayDeque<>()).addLast(timestamp);
    }

    boolean removeLast(UUID killer, UUID victim, long timestamp) {
        Pair pair = new Pair(killer, victim);
        ArrayDeque<Long> timestamps = history.get(pair);
        if (timestamps == null || timestamps.isEmpty() || timestamps.peekLast() != timestamp) {
            return false;
        }
        timestamps.removeLast();
        if (timestamps.isEmpty()) history.remove(pair);
        return true;
    }

    void restore(UUID killer, UUID victim, List<Long> timestamps, long now, long windowMillis) {
        ArrayDeque<Long> restored = new ArrayDeque<>();
        timestamps.stream().filter(value -> value != null && value > 0L).sorted().forEach(restored::addLast);
        prune(restored, now, windowMillis);
        if (!restored.isEmpty()) {
            history.put(new Pair(killer, victim), restored);
        }
    }

    Map<Pair, List<Long>> snapshot(long now, long windowMillis) {
        Map<Pair, List<Long>> snapshot = new HashMap<>();
        history.entrySet().removeIf(entry -> {
            prune(entry.getValue(), now, windowMillis);
            if (entry.getValue().isEmpty()) {
                return true;
            }
            snapshot.put(entry.getKey(), new ArrayList<>(entry.getValue()));
            return false;
        });
        return snapshot;
    }

    private void prune(ArrayDeque<Long> timestamps, long now, long windowMillis) {
        long cutoff = now - Math.max(1L, windowMillis);
        while (!timestamps.isEmpty() && timestamps.peekFirst() <= cutoff) {
            timestamps.removeFirst();
        }
    }
}
