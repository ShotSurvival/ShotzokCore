package com.shotzok.freekeys;

import java.util.List;
import java.util.UUID;

public record FreeKeysSnapshot(
        UUID currentCampaignId,
        List<FreeKeysCampaign> campaigns,
        List<FreeKeysClaim> claims
) {
    public FreeKeysSnapshot {
        campaigns = campaigns == null ? List.of() : List.copyOf(campaigns);
        claims = claims == null ? List.of() : List.copyOf(claims);
    }

    public static FreeKeysSnapshot empty() {
        return new FreeKeysSnapshot(null, List.of(), List.of());
    }
}
