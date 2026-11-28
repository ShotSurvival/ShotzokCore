package com.shotzok.advancementxp.challenge;

public enum ChallengeXpAwardStatus {
    APPLIED,
    ALREADY_APPLIED,
    CONFLICT,
    STORAGE_UNAVAILABLE,
    /**
     * The Keys provider refused the deposit often enough that automatic claim
     * recovery must stop retrying it. Nothing was paid and the award proof was
     * rolled back; the prepared claim is kept for a later restart.
     */
    REJECTED
}
