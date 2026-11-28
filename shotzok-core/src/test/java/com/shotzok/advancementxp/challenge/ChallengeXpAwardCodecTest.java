package com.shotzok.advancementxp.challenge;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class ChallengeXpAwardCodecTest {
    @Test
    void receiptIsDeterministicAndBindsEveryImmutableInput() {
        ChallengeXpAwardRequest request = request(100L);

        byte[] first = ChallengeXpAwardCodec.receipt(
                request,
                4,
                15L,
                2);
        assertArrayEquals(
                first,
                ChallengeXpAwardCodec.receipt(request, 4, 15L, 2));
        assertFalse(java.util.Arrays.equals(
                first,
                ChallengeXpAwardCodec.receipt(request, 4, 16L, 2)));
        assertFalse(java.util.Arrays.equals(
                first,
                ChallengeXpAwardCodec.receipt(request(101L), 4, 15L, 2)));
    }

    @Test
    void invalidInputsFailBeforeEncoding() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new ChallengeXpAwardRequest(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        0L,
                        new byte[32],
                        new byte[32],
                        1L));
        assertThrows(
                IllegalArgumentException.class,
                () -> ChallengeXpAwardCodec.receipt(
                        request(1L),
                        0,
                        0L,
                        0));
    }

    private static ChallengeXpAwardRequest request(long adjustedXp) {
        byte[] previous = new byte[32];
        byte[] next = new byte[32];
        java.util.Arrays.fill(next, (byte) 1);
        return new ChallengeXpAwardRequest(
                UUID.fromString("10000000-0000-0000-0000-000000000001"),
                UUID.fromString("20000000-0000-0000-0000-000000000002"),
                1L,
                previous,
                next,
                adjustedXp);
    }
}
