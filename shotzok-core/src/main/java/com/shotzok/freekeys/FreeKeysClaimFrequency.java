package com.shotzok.freekeys;

public enum FreeKeysClaimFrequency {
    LIFETIME,
    PER_CAMPAIGN;

    public FreeKeysClaimFrequency next() {
        return this == LIFETIME ? PER_CAMPAIGN : LIFETIME;
    }
}
