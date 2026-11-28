package com.shotzok.freekeys;

public record FreeKeysClaimResult(Status status, FreeKeysCampaign campaign) {
    public boolean successful() {
        return status == Status.SUCCESS;
    }

    public enum Status {
        SUCCESS,
        NO_ACTIVE_CAMPAIGN,
        NOT_NEW_PLAYER,
        NEW_PLAYER_WINDOW_EXPIRED,
        TOO_MUCH_PLAYTIME,
        ALREADY_CLAIMED,
        MAXIMUM_CLAIMS_REACHED,
        ECONOMY_UNAVAILABLE,
        STORAGE_ERROR
    }
}
