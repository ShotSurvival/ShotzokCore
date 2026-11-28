package com.shotzok.freekeys;

public enum FreeKeysEligibility {
    ALL_PLAYERS,
    NEW_PLAYERS,
    MAX_PLAYTIME;

    public FreeKeysEligibility next() {
        FreeKeysEligibility[] values = values();
        return values[(ordinal() + 1) % values.length];
    }
}
