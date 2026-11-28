package com.shotzok.advancementxp.api;

import java.util.UUID;

public interface AdvancementXpApi {
    int getLevel(UUID uuid);

    long getXp(UUID uuid);

    long getTotalXp(UUID uuid);

    long getXpForNextLevel(UUID uuid);

    long getRemainingXp(UUID uuid);

    int getProgressPercent(UUID uuid);

    int getRebirths(UUID uuid);

    double getXpMultiplier(UUID uuid);

    /** @deprecated Rebirths no longer affect key rewards. */
    @Deprecated(forRemoval = true)
    default double getKeyMultiplier(UUID uuid) {
        return 1D;
    }
}
