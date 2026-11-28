package com.shotzok.freekeys;

import java.util.Locale;
import java.util.UUID;

public record FreeKeysCampaign(
        UUID id,
        String internalName,
        String createdBy,
        long createdAtMillis,
        long startsAtMillis,
        long endsAtMillis,
        long rewardKeys,
        String currency,
        FreeKeysEligibility eligibility,
        long newPlayerWindowSeconds,
        long maximumPlaytimeSeconds,
        int maximumClaims,
        FreeKeysClaimFrequency claimFrequency,
        long stoppedAtMillis
) {
    public FreeKeysCampaign {
        if (id == null) {
            throw new IllegalArgumentException("Campaign ID is required.");
        }
        internalName = internalName == null ? "" : internalName.trim();
        if (!internalName.matches("[A-Za-z0-9_-]{3,48}")) {
            throw new IllegalArgumentException("Internal name must be 3-48 letters, numbers, underscores, or dashes.");
        }
        createdBy = createdBy == null || createdBy.isBlank() ? "unknown" : createdBy.trim();
        if (createdAtMillis <= 0L || startsAtMillis <= 0L || endsAtMillis <= startsAtMillis) {
            throw new IllegalArgumentException("Campaign timestamps are invalid.");
        }
        if (rewardKeys <= 0L) {
            throw new IllegalArgumentException("Reward must be positive.");
        }
        currency = currency == null ? "" : currency.trim().toLowerCase(Locale.ROOT);
        if (currency.isBlank()) {
            throw new IllegalArgumentException("Currency is required.");
        }
        if (eligibility == null || claimFrequency == null) {
            throw new IllegalArgumentException("Eligibility and claim frequency are required.");
        }
        newPlayerWindowSeconds = Math.max(0L, newPlayerWindowSeconds);
        maximumPlaytimeSeconds = Math.max(1L, maximumPlaytimeSeconds);
        maximumClaims = Math.max(0, maximumClaims);
        stoppedAtMillis = Math.max(0L, stoppedAtMillis);
    }

    public Status status(long nowMillis) {
        if (stoppedAtMillis > 0L || nowMillis >= endsAtMillis) {
            return Status.ENDED;
        }
        if (nowMillis < startsAtMillis) {
            return Status.SCHEDULED;
        }
        return Status.ACTIVE;
    }

    public boolean acceptsClaims(long nowMillis) {
        return status(nowMillis) == Status.ACTIVE;
    }

    public FreeKeysCampaign stopped(long nowMillis) {
        return new FreeKeysCampaign(
                id, internalName, createdBy, createdAtMillis, startsAtMillis, endsAtMillis,
                rewardKeys, currency, eligibility, newPlayerWindowSeconds,
                maximumPlaytimeSeconds, maximumClaims, claimFrequency,
                Math.max(1L, nowMillis));
    }

    public FreeKeysCampaign extended(long extensionMillis) {
        if (extensionMillis <= 0L) {
            throw new IllegalArgumentException("Extension must be positive.");
        }
        return new FreeKeysCampaign(
                id, internalName, createdBy, createdAtMillis, startsAtMillis,
                Math.addExact(endsAtMillis, extensionMillis),
                rewardKeys, currency, eligibility, newPlayerWindowSeconds,
                maximumPlaytimeSeconds, maximumClaims, claimFrequency, stoppedAtMillis);
    }

    public enum Status {
        SCHEDULED,
        ACTIVE,
        ENDED
    }
}
