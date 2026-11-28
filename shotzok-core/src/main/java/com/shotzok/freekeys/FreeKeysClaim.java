package com.shotzok.freekeys;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;

/** Historical group fields are retained for audit only; claim eligibility uses playerId. */
public record FreeKeysClaim(
        UUID id,
        UUID campaignId,
        UUID playerId,
        String playerName,
        UUID altGroupId,
        Set<UUID> blockedAccounts,
        long firstPlayedMillis,
        long claimedAtMillis,
        long playtimeSeconds,
        long rewardKeys,
        Status status
) {
    public FreeKeysClaim {
        if (id == null || campaignId == null || playerId == null || status == null) {
            throw new IllegalArgumentException("Claim identity is incomplete.");
        }
        playerName = playerName == null || playerName.isBlank()
                ? playerId.toString().substring(0, 8)
                : playerName.trim();
        Set<UUID> safeAccounts = new LinkedHashSet<>(
                blockedAccounts == null ? Set.of() : blockedAccounts);
        safeAccounts.remove(null);
        safeAccounts.add(playerId);
        blockedAccounts = Set.copyOf(safeAccounts);
        firstPlayedMillis = Math.max(0L, firstPlayedMillis);
        claimedAtMillis = Math.max(1L, claimedAtMillis);
        playtimeSeconds = Math.max(0L, playtimeSeconds);
        rewardKeys = Math.max(1L, rewardKeys);
    }

    public FreeKeysClaim completed() {
        return new FreeKeysClaim(
                id, campaignId, playerId, playerName, altGroupId, blockedAccounts,
                firstPlayedMillis, claimedAtMillis, playtimeSeconds, rewardKeys,
                Status.COMPLETED);
    }

    public enum Status {
        PENDING,
        COMPLETED
    }
}
