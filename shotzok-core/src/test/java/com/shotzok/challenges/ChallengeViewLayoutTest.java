package com.shotzok.challenges;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.challenges.phase3.ChallengeProgressSnapshot;
import com.shotzok.challenges.sell.SellChallengeDefinition;
import com.shotzok.economy.money.MoneyAmount;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

class ChallengeViewLayoutTest {
    private static final UUID PLAYER =
            UUID.fromString("dddddddd-dddd-dddd-dddd-dddddddddddd");
    private static final String TODAY = "2026-09-26";
    private static final String YESTERDAY = "2026-09-25";
    private static final String OLDER = "2026-09-20";

    @Test
    void historicClaimablesNeverPushTodaysChallengesOutOfTheMenu() {
        List<ChallengeRuntimeView.Entry> today = new ArrayList<>();
        for (String id : List.of("farming_a", "farming_b", "farming_c",
                "mob_a", "mining_a")) {
            today.add(entry(id, TODAY, 0L, true));
        }
        List<ChallengeRuntimeView.Entry> historic = List.of(
                entry("farming_x", OLDER, 1L, false),
                entry("mob_y", YESTERDAY, 2L, false));

        List<ChallengeRuntimeView.Entry> combined =
                ChallengeViewLayout.combine(today, List.of(), historic);
        ChallengeViewLayout.Split split = ChallengeViewLayout.split(combined, 5);

        assertEquals(today, split.displayed());
        assertEquals(historic, split.overflowClaimable());
        // The full view still carries every entry for auto-claim and pins.
        assertEquals(7, combined.size());
    }

    @Test
    void spareSlotsShowClaimablesAndOnlyTheRestOverflow() {
        List<ChallengeRuntimeView.Entry> today = List.of(
                entry("farming_a", TODAY, 0L, true),
                entry("mob_a", TODAY, 1L, true));
        List<ChallengeRuntimeView.Entry> inactive = List.of(
                entry("farming_off", TODAY, 1L, false));
        List<ChallengeRuntimeView.Entry> historic = List.of(
                entry("farming_x", OLDER, 1L, false),
                entry("mob_y", YESTERDAY, 1L, false));

        ChallengeViewLayout.Split split = ChallengeViewLayout.split(
                ChallengeViewLayout.combine(today, inactive, historic), 4);

        assertEquals(List.of(today.get(0), today.get(1), inactive.getFirst(),
                historic.getFirst()), split.displayed());
        assertEquals(List.of(historic.get(1)), split.overflowClaimable());
    }

    @Test
    void todaysUnfinishedChallengesThatDoNotFitAreNotOfferedAsClaims() {
        List<ChallengeRuntimeView.Entry> today = List.of(
                entry("farming_a", TODAY, 0L, true),
                entry("farming_b", TODAY, 0L, true));

        ChallengeViewLayout.Split split = ChallengeViewLayout.split(today, 1);

        assertEquals(List.of(today.getFirst()), split.displayed());
        assertTrue(split.overflowClaimable().isEmpty());
    }

    @Test
    void deactivatedDefinitionsKeepTheirCurrentCycleClaimableRuns() {
        List<ChallengeProgressSnapshot> claimable = List.of(
                progress("farming_a", TODAY, 1L),
                progress("mob_off", TODAY, 2L),
                progress("farming_off", TODAY, 1L),
                progress("mining_x", YESTERDAY, 1L));

        List<ChallengeProgressSnapshot> inactive =
                ChallengeViewLayout.inactiveCurrentClaimables(
                        TODAY, Set.of("farming_a"), claimable);
        List<ChallengeProgressSnapshot> historic =
                ChallengeViewLayout.historicClaimables(TODAY, claimable);

        assertEquals(List.of("farming_off", "mob_off"), inactive.stream()
                .map(ChallengeProgressSnapshot::definitionId).toList());
        assertEquals(List.of("mining_x"), historic.stream()
                .map(ChallengeProgressSnapshot::definitionId).toList());
    }

    @Test
    void historicClaimablesAreOrderedOldestCycleFirst() {
        List<ChallengeProgressSnapshot> historic =
                ChallengeViewLayout.historicClaimables(TODAY, List.of(
                        progress("mob_y", YESTERDAY, 1L),
                        progress("farming_x", OLDER, 1L),
                        progress("farming_a", YESTERDAY, 1L)));

        assertEquals(List.of(OLDER + "/farming_x", YESTERDAY + "/farming_a",
                        YESTERDAY + "/mob_y"),
                historic.stream()
                        .map(value -> value.cycleId() + "/" + value.definitionId())
                        .toList());
    }

    private static ChallengeRuntimeView.Entry entry(
            String id,
            String cycleId,
            long claimableRuns,
            boolean active
    ) {
        return new ChallengeRuntimeView.Entry(
                definition(id),
                progress(id, cycleId, claimableRuns),
                false,
                active);
    }

    private static ChallengeProgressSnapshot progress(
            String id,
            String cycleId,
            long claimableRuns
    ) {
        return new ChallengeProgressSnapshot(
                PLAYER,
                cycleId,
                id,
                claimableRuns * 100L,
                claimableRuns > 0L ? 100L : 0L,
                100L,
                0L,
                claimableRuns,
                false,
                1L);
    }

    private static SellChallengeDefinition definition(String id) {
        return new SellChallengeDefinition(
                id,
                id.substring(id.indexOf('_') + 1),
                id.startsWith("mob") ? ChallengeCategory.MOB
                        : id.startsWith("mining") ? ChallengeCategory.MINING
                        : ChallengeCategory.FARMING,
                true,
                id,
                "Earn %target%",
                Material.WHEAT,
                Set.of(Material.WHEAT),
                MoneyAmount.ofCents(100L),
                5L,
                "0".repeat(64));
    }
}
