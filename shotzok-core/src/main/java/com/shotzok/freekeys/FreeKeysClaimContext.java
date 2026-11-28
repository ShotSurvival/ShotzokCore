package com.shotzok.freekeys;

import java.util.UUID;

public record FreeKeysClaimContext(
        UUID playerId,
        String playerName,
        long firstPlayedMillis,
        long playtimeSeconds,
        boolean eligibilityBypass
) {
    public FreeKeysClaimContext {
        if (playerId == null) {
            throw new IllegalArgumentException("Player ID is required.");
        }
        playerName = playerName == null ? "" : playerName.trim();
        firstPlayedMillis = Math.max(0L, firstPlayedMillis);
        playtimeSeconds = Math.max(0L, playtimeSeconds);
    }
}
