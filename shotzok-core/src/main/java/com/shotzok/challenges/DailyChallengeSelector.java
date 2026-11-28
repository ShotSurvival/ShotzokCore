package com.shotzok.challenges;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Random;

final class DailyChallengeSelector {
    List<ChallengeDefinition> select(
            String cycleId,
            List<ChallengeDefinition> farming,
            List<ChallengeDefinition> mobs,
            List<ChallengeDefinition> mining,
            int farmingCount,
            int mobCount,
            int miningCount) {
        long day = LocalDate.parse(cycleId).toEpochDay();
        List<ChallengeDefinition> selected = new ArrayList<>();
        selected.addAll(pick(farming, farmingCount, day ^ 0x46A24C91L));
        selected.addAll(pick(mobs, mobCount, day ^ 0x4D4F4253L));
        selected.addAll(pick(mining, miningCount, day ^ 0x4D494E45L));
        return List.copyOf(selected);
    }

    private List<ChallengeDefinition> pick(List<ChallengeDefinition> definitions, int count, long seed) {
        List<ChallengeDefinition> shuffled = new ArrayList<>(definitions);
        shuffled.sort(Comparator.comparing(ChallengeDefinition::id));
        Collections.shuffle(shuffled, new Random(seed));
        return shuffled.stream().limit(Math.max(0, count)).toList();
    }
}
