package com.shotzok.challenges;

import java.util.HashMap;
import java.util.Map;

final class CascadeCropDropTracker {
    private final Map<BlockKey, PendingDrop> pending = new HashMap<>();

    void arm(
            String world,
            int x,
            int y,
            int z,
            String itemMaterial,
            ChallengeDropPolicy.Identity identity,
            long expiresAtMillis
    ) {
        pending.put(new BlockKey(world, x, y, z), new PendingDrop(itemMaterial, identity, expiresAtMillis));
    }

    ChallengeDropPolicy.Identity claim(
            String world,
            int x,
            int y,
            int z,
            String itemMaterial,
            int amount,
            long nowMillis
    ) {
        pending.entrySet().removeIf(entry -> entry.getValue().expiresAtMillis() < nowMillis);
        BlockKey key = new BlockKey(world, x, y, z);
        PendingDrop drop = pending.get(key);
        if (drop == null || amount != 1 || !drop.itemMaterial().equals(itemMaterial)) {
            return null;
        }
        pending.remove(key);
        return drop.identity();
    }

    int size() {
        return pending.size();
    }

    private record BlockKey(String world, int x, int y, int z) {
    }

    private record PendingDrop(
            String itemMaterial,
            ChallengeDropPolicy.Identity identity,
            long expiresAtMillis
    ) {
    }
}
