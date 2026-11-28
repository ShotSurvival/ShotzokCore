package com.shotzok.challenges;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

class DailyChallengeSelectorTest {
    private final DailyChallengeSelector selector = new DailyChallengeSelector();

    @Test
    void selectsThreeUniqueFarmingAndOneOfEachOtherCategory() {
        List<ChallengeDefinition> selected = selector.select(
                "2026-07-12",
                definitions(ChallengeCategory.FARMING, "carrots", "wheat", "bamboo", "berries"),
                definitions(ChallengeCategory.MOB, "zombie", "creeper"),
                definitions(ChallengeCategory.MINING, "stone", "dirt"),
                3, 1, 1);
        assertEquals(5, selected.size());
        assertEquals(3, selected.stream().filter(value -> value.category() == ChallengeCategory.FARMING).count());
        assertEquals(5, selected.stream().map(ChallengeDefinition::id).distinct().count());
    }

    @Test
    void selectionIsStableForTheSameCycle() {
        List<ChallengeDefinition> farming = definitions(ChallengeCategory.FARMING, "a", "b", "c", "d", "e", "f");
        List<String> first = selector.select("2026-07-12", farming, List.of(), List.of(), 3, 0, 0).stream().map(ChallengeDefinition::id).toList();
        List<String> second = selector.select("2026-07-12", farming, List.of(), List.of(), 3, 0, 0).stream().map(ChallengeDefinition::id).toList();
        assertEquals(first, second);
    }

    private List<ChallengeDefinition> definitions(ChallengeCategory category, String... ids) {
        return java.util.Arrays.stream(ids)
                .map(id -> new ChallengeDefinition(id, category, id, id, Material.PAPER, 1, 1L, Material.AIR, List.of(), List.of(), false, 1))
                .toList();
    }
}
