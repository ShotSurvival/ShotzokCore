package com.shotzok.freekeys;

import java.util.UUID;

final class FreeKeysDraft {
    String internalName = "";
    long rewardKeys;
    long startsAtMillis;
    long durationMillis;
    FreeKeysEligibility eligibility;
    long newPlayerWindowSeconds;
    long maximumPlaytimeSeconds;
    int maximumClaims;
    FreeKeysClaimFrequency claimFrequency;

    FreeKeysDraft(
            long rewardKeys,
            long startsAtMillis,
            long durationMillis,
            FreeKeysEligibility eligibility,
            long newPlayerWindowSeconds,
            long maximumPlaytimeSeconds,
            int maximumClaims,
            FreeKeysClaimFrequency claimFrequency
    ) {
        this.rewardKeys = rewardKeys;
        this.startsAtMillis = startsAtMillis;
        this.durationMillis = durationMillis;
        this.eligibility = eligibility;
        this.newPlayerWindowSeconds = newPlayerWindowSeconds;
        this.maximumPlaytimeSeconds = maximumPlaytimeSeconds;
        this.maximumClaims = maximumClaims;
        this.claimFrequency = claimFrequency;
    }

    FreeKeysCampaign campaign(String creator, String currency, long nowMillis) {
        long effectiveStart = startsAtMillis <= 0L ? nowMillis : startsAtMillis;
        long effectiveEnd = Math.addExact(effectiveStart, durationMillis);
        if (effectiveEnd <= nowMillis) {
            throw new IllegalArgumentException("The scheduled campaign would already be over.");
        }
        return new FreeKeysCampaign(
                UUID.randomUUID(),
                internalName,
                creator,
                nowMillis,
                effectiveStart,
                effectiveEnd,
                rewardKeys,
                currency,
                eligibility,
                newPlayerWindowSeconds,
                maximumPlaytimeSeconds,
                maximumClaims,
                claimFrequency,
                0L);
    }
}
