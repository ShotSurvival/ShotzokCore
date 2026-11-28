package com.shotzok.challenges;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.shotzok.challenges.ShotzokChallengesPlugin.ClaimGate;
import org.junit.jupiter.api.Test;

class ChallengeClaimGateTest {
    @Test
    void rapidSecondClickOnAnInFlightClaimIsPendingNotFailed() {
        // The award proof is dropped while the first click's claim is applied.
        assertEquals(ClaimGate.PENDING,
                ShotzokChallengesPlugin.claimGate(false, true, false, true));
    }

    @Test
    void unverifiedProofWithoutAPendingClaimStillFails() {
        assertEquals(ClaimGate.FAILED,
                ShotzokChallengesPlugin.claimGate(false, false, false, true));
    }

    @Test
    void resetOrBlockedProofFailsEvenWithAPendingClaim() {
        assertEquals(ClaimGate.FAILED,
                ShotzokChallengesPlugin.claimGate(true, true, true, true));
    }

    @Test
    void verifiedProofPreparesOnlyAReadyChallenge() {
        assertEquals(ClaimGate.PREPARE,
                ShotzokChallengesPlugin.claimGate(false, false, true, true));
        assertEquals(ClaimGate.NOT_READY,
                ShotzokChallengesPlugin.claimGate(false, false, true, false));
    }
}
