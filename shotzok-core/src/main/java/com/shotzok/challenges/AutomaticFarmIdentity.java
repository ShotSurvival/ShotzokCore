package com.shotzok.challenges;

import java.util.UUID;

record AutomaticFarmIdentity(
        String batch,
        String challengeId,
        UUID productionId,
        long createdAtMillis,
        int physicalQuantity,
        int creditQuantity
) {
    AutomaticFarmIdentity(String batch, String challengeId, UUID productionId, long createdAtMillis) {
        this(batch, challengeId, productionId, createdAtMillis, -1, -1);
    }
}
