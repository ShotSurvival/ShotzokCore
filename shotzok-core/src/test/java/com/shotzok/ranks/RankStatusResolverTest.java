package com.shotzok.ranks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

final class RankStatusResolverTest {
    private static final Instant NOW = Instant.parse("2026-08-09T12:00:00Z");

    @Test
    void primaryTemporaryRankReportsItsExactExpiry() {
        Instant expiry = NOW.plus(Duration.ofDays(30));

        RankStatusResolver.RankStatus result = RankStatusResolver.resolve(
                "creator",
                List.of(
                        new RankStatusResolver.Membership("default", null),
                        new RankStatusResolver.Membership("creator", expiry)),
                Set.of("default"),
                group -> Map.of("creator", 100).getOrDefault(group, 0),
                NOW).orElseThrow();

        assertEquals("creator", result.groupName());
        assertEquals(expiry, result.expiry());
        assertTrue(result.temporary());
    }

    @Test
    void weightedTemporaryRankStillWorksWhenPrimaryCalculationSaysDefault() {
        Instant expiry = NOW.plus(Duration.ofDays(7));

        RankStatusResolver.RankStatus result = RankStatusResolver.resolve(
                "default",
                List.of(new RankStatusResolver.Membership(
                        "survival-plus", expiry)),
                Set.of("default"),
                group -> group.equals("survival-plus") ? 50 : 0,
                NOW).orElseThrow();

        assertEquals("survival-plus", result.groupName());
        assertEquals(expiry, result.expiry());
    }

    @Test
    void expiredPrimaryIsNeverMisreportedAsPermanent() {
        assertTrue(RankStatusResolver.resolve(
                "creator",
                List.of(new RankStatusResolver.Membership(
                        "creator", NOW.minusSeconds(1))),
                Set.of("default"),
                ignored -> 100,
                NOW).isEmpty());
    }

    @Test
    void inactiveContextualPrimaryIsNeverMisreportedAsPermanent() {
        assertTrue(RankStatusResolver.resolve(
                "creator",
                List.of(new RankStatusResolver.Membership(
                        "creator", NOW.plusSeconds(60), false)),
                Set.of("default"),
                ignored -> 100,
                NOW).isEmpty());
    }

    @Test
    void nonIgnoredPrimaryWithoutDirectNodeIsPermanent() {
        RankStatusResolver.RankStatus result = RankStatusResolver.resolve(
                "admin", List.of(), Set.of("default"), ignored -> 100, NOW)
                .orElseThrow();

        assertEquals("admin", result.groupName());
        assertFalse(result.temporary());
    }

    @Test
    void defaultOnlyPlayerHasNoRank() {
        assertTrue(RankStatusResolver.resolve(
                "default",
                List.of(new RankStatusResolver.Membership("default", null)),
                Set.of("default"),
                ignored -> 0,
                NOW).isEmpty());
    }
}
