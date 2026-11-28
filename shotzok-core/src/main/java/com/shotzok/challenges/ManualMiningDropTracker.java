package com.shotzok.challenges;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

final class ManualMiningDropTracker {
    private final List<PendingDrop> pending = new ArrayList<>();

    void arm(
            String world,
            int x,
            int y,
            int z,
            String challengeId,
            String blockMaterial,
            String itemMaterial,
            UUID breaker,
            long nowMillis,
            long expiresAtMillis
    ) {
        pending.removeIf(drop -> drop.expiresAtMillis() < nowMillis);
        pending.removeIf(drop -> drop.world().equals(world)
                && drop.x() == x
                && drop.y() == y
                && drop.z() == z);
        pending.add(new PendingDrop(
                world,
                x,
                y,
                z,
                challengeId,
                blockMaterial,
                itemMaterial,
                breaker,
                expiresAtMillis));
    }

    Identity claim(String world, int x, int y, int z, String blockMaterial, long nowMillis) {
        pending.removeIf(drop -> drop.expiresAtMillis() < nowMillis);
        for (int index = 0; index < pending.size(); index++) {
            PendingDrop drop = pending.get(index);
            if (drop.world().equals(world)
                    && drop.x() == x
                    && drop.y() == y
                    && drop.z() == z
                    && drop.blockMaterial().equals(blockMaterial)) {
                pending.remove(index);
                return new Identity(drop.challengeId(), drop.itemMaterial(), drop.breaker());
            }
        }
        return null;
    }

    record Identity(String challengeId, String itemMaterial, UUID breaker) {
    }

    private record PendingDrop(
            String world,
            int x,
            int y,
            int z,
            String challengeId,
            String blockMaterial,
            String itemMaterial,
            UUID breaker,
            long expiresAtMillis
    ) {
    }
}
