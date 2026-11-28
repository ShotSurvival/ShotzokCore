package com.shotzok.challenges;

import java.util.HashMap;
import java.util.Map;

final class DispenserSeaPickleGrowthTracker {
    private final Map<Position, PendingGrowth> pending = new HashMap<>();

    void arm(
            String world,
            int x,
            int y,
            int z,
            int previousPickles,
            long expiresAtMillis
    ) {
        pending.put(
                new Position(world, x, y, z),
                new PendingGrowth(previousPickles, expiresAtMillis));
    }

    boolean claimGrowth(
            String world,
            int x,
            int y,
            int z,
            int currentPickles,
            long nowMillis
    ) {
        pending.entrySet().removeIf(entry -> entry.getValue().expiresAtMillis() < nowMillis);
        Position position = new Position(world, x, y, z);
        PendingGrowth growth = pending.get(position);
        if (growth == null || currentPickles <= growth.previousPickles()) {
            return false;
        }
        pending.remove(position);
        return true;
    }

    int size() {
        return pending.size();
    }

    private record Position(String world, int x, int y, int z) {
    }

    private record PendingGrowth(int previousPickles, long expiresAtMillis) {
    }
}
