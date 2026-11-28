package com.shotzok.challenges;

import java.util.ArrayList;
import java.util.List;

final class AutomaticCropDropTracker {
    private final List<PendingDrop> pending = new ArrayList<>();

    void arm(String world, int x, int y, int z, String itemMaterial, String challengeId, long expiresAtMillis) {
        pending.removeIf(drop -> drop.world().equals(world) && drop.x() == x && drop.y() == y && drop.z() == z);
        pending.add(new PendingDrop(world, x, y, z, itemMaterial, challengeId, expiresAtMillis));
    }

    String claim(String world, int x, int y, int z, String itemMaterial, long nowMillis) {
        pending.removeIf(drop -> drop.expiresAtMillis() < nowMillis);
        for (int index = 0; index < pending.size(); index++) {
            PendingDrop drop = pending.get(index);
            if (drop.world().equals(world)
                    && drop.itemMaterial().equals(itemMaterial)
                    && Math.abs(drop.x() - x) <= 1
                    && Math.abs(drop.y() - y) <= 1
                    && Math.abs(drop.z() - z) <= 1) {
                pending.remove(index);
                return drop.challengeId();
            }
        }
        return null;
    }

    boolean discardExact(String world, int x, int y, int z, String itemMaterial) {
        return pending.removeIf(drop -> drop.world().equals(world)
                && drop.x() == x
                && drop.y() == y
                && drop.z() == z
                && drop.itemMaterial().equals(itemMaterial));
    }

    int size() {
        return pending.size();
    }

    private record PendingDrop(
            String world,
            int x,
            int y,
            int z,
            String itemMaterial,
            String challengeId,
            long expiresAtMillis
    ) {
    }
}
