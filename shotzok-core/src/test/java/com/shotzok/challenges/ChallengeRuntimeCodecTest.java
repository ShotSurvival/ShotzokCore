package com.shotzok.challenges;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.challenges.phase3.ChallengeCycleSnapshot;
import com.shotzok.challenges.phase3.ChallengeSellDefinition;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ChallengeRuntimeCodecTest {
    @Test
    void selectionIdentityIsCanonicalAndTimeBound() {
        Instant effective = Instant.parse("2026-07-30T12:00:00Z");

        var first = ChallengeRuntimeCodec.selection(
                "2026-07-30",
                effective,
                List.of("mining_stone", "farming_wheat"));
        var replay = ChallengeRuntimeCodec.selection(
                "2026-07-30",
                effective,
                List.of("farming_wheat", "mining_stone"));

        assertEquals(first.eventId(), replay.eventId());
        assertArrayEquals(first.selectionSha256(), replay.selectionSha256());
        assertEquals(
                List.of("farming_wheat", "mining_stone"),
                first.activeDefinitionIds());
        assertNotEquals(
                first.eventId(),
                ChallengeRuntimeCodec.selection(
                        "2026-07-30",
                        effective.plusMillis(1L),
                        first.activeDefinitionIds()).eventId());
    }

    @Test
    void claimAndAdjustmentBindRunAndFrozenXp() {
        UUID player =
                UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");

        UUID first = ChallengeRuntimeCodec.claimId(
                player,
                "2026-07-30",
                "farming_wheat",
                1L);
        assertEquals(
                first,
                ChallengeRuntimeCodec.claimId(
                        player,
                        "2026-07-30",
                        "farming_wheat",
                        1L));
        assertNotEquals(
                first,
                ChallengeRuntimeCodec.claimId(
                        player,
                        "2026-07-30",
                        "farming_wheat",
                        2L));

        byte[] adjustment = ChallengeRuntimeCodec.adjustment(
                player,
                "2026-07-30",
                "farming_wheat",
                1L,
                50L,
                55L);
        org.junit.jupiter.api.Assertions.assertFalse(
                java.util.Arrays.equals(
                        adjustment,
                        ChallengeRuntimeCodec.adjustment(
                                player,
                                "2026-07-30",
                                "farming_wheat",
                                1L,
                                50L,
                                56L)));
    }

    @Test
    void missingSelectionCanRecoverOnlyUnderTheExactPersistedPolicy() {
        Instant start = Instant.parse("2026-07-30T00:00:00Z");
        byte[] policy = java.util.HexFormat.of().parseHex("ab".repeat(32));
        ChallengeCycleSnapshot cycle = new ChallengeCycleSnapshot(
                "2026-07-30",
                20_664L,
                start,
                start.plus(Duration.ofDays(1)),
                policy,
                List.of(new ChallengeSellDefinition(
                        "farming_wheat",
                        100L,
                        50L,
                        List.of("minecraft:wheat"),
                        new byte[32])));

        assertTrue(ShotzokChallengesPlugin.policyMatches(
                cycle,
                "ab".repeat(32)));
        assertFalse(ShotzokChallengesPlugin.policyMatches(
                cycle,
                "cd".repeat(32)));
    }
}
