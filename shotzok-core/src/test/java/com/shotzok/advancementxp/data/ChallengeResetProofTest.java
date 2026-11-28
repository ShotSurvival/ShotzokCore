package com.shotzok.advancementxp.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class ChallengeResetProofTest {
    @Test
    void initialAndAppliedProofsArePlayerBound() {
        UUID playerId = UUID.randomUUID();
        UUID resetId = UUID.randomUUID();
        ChallengeResetProof initial = ChallengeResetProof.initial();
        assertTrue(initial.validFor(playerId));
        assertTrue(initial.operationId().isEmpty());

        ChallengeResetProof applied = ChallengeResetProof.applied(
                resetId,
                playerId);
        assertTrue(applied.validFor(playerId));
        assertTrue(applied.matches(resetId, playerId));
        assertFalse(applied.validFor(UUID.randomUUID()));
        assertEquals(resetId, applied.operationId().orElseThrow());

        ChallengeResetProof reloaded = ChallengeResetProof.stored(
                applied.storedOperationId(),
                applied.storedPlayerId());
        assertTrue(reloaded.matches(resetId, playerId));
    }

    @Test
    void malformedOrCopiedProofFailsClosedAndRetainsRawEvidence() {
        UUID playerId = UUID.randomUUID();
        ChallengeResetProof malformed = ChallengeResetProof.stored(
                "owner-corrupt-operation",
                playerId);
        assertFalse(malformed.validFor(playerId));
        assertEquals(
                "owner-corrupt-operation",
                malformed.storedOperationId());
        assertThrows(
                IllegalStateException.class,
                malformed::operationId);

        ChallengeResetProof copied = ChallengeResetProof.applied(
                UUID.randomUUID(),
                UUID.randomUUID());
        assertFalse(copied.validFor(playerId));
    }
}
