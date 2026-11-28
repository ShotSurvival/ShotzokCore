package com.shotzok.advancementxp.data;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class ChallengeAwardProofTest {
    @Test
    void initialAndAppliedProofsRoundTripExactly() {
        ChallengeAwardProof initial = ChallengeAwardProof.initial();
        assertTrue(initial.valid());
        assertEquals(0L, initial.sequence());
        assertTrue(initial.operationId().isEmpty());

        byte[] chain = bytes(1);
        byte[] receipt = bytes(2);
        UUID operationId = UUID.randomUUID();
        ChallengeAwardProof applied = ChallengeAwardProof.applied(
                7L,
                chain,
                operationId,
                receipt);
        chain[0] = 99;
        receipt[0] = 99;

        assertTrue(applied.valid());
        assertEquals(7L, applied.sequence());
        assertEquals(operationId, applied.operationId().orElseThrow());
        assertArrayEquals(bytes(1), applied.chainSha256Bytes());
        assertArrayEquals(bytes(2), applied.receiptSha256Bytes().orElseThrow());

        ChallengeAwardProof reloaded = ChallengeAwardProof.stored(
                applied.storedSequence(),
                applied.storedChainSha256(),
                applied.storedOperationId(),
                applied.storedReceiptSha256());
        assertTrue(reloaded.valid());
        assertEquals(7L, reloaded.sequence());
        assertArrayEquals(bytes(1), reloaded.chainSha256Bytes());
    }

    @Test
    void malformedStoredProofIsRetainedAndFailsClosed() {
        ChallengeAwardProof proof = ChallengeAwardProof.stored(
                "not-a-sequence",
                "owner-corrupt-chain",
                "owner-corrupt-operation",
                "owner-corrupt-receipt");

        assertFalse(proof.valid());
        assertEquals("not-a-sequence", proof.storedSequence());
        assertEquals("owner-corrupt-chain", proof.storedChainSha256());
        assertThrows(IllegalStateException.class, proof::sequence);
        assertThrows(IllegalStateException.class, proof::chainSha256Bytes);
    }

    private static byte[] bytes(int seed) {
        byte[] value = new byte[32];
        java.util.Arrays.fill(value, (byte) seed);
        return value;
    }
}
