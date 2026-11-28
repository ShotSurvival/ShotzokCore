package com.shotzok.challenges;

import com.shotzok.challenges.phase3.ChallengeProgressSnapshot;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Orders and splits a player's Challenge entries.
 *
 * <p>Today's active Challenges always come first. Retained claimable runs follow:
 * first current-cycle runs of definitions deactivated mid-cycle, then earlier
 * cycles oldest first. The menu shows as many entries as it has Challenge slots,
 * so a retained run can never push one of today's Challenges out of the menu;
 * claimable runs that do not fit are reached through the unclaimed-rewards
 * button instead.
 */
final class ChallengeViewLayout {
    private ChallengeViewLayout() {
    }

    /**
     * Current-cycle claimable runs of definitions that are no longer in today's
     * active selection. They still hold earned progress, so they stay claimable.
     */
    static List<ChallengeProgressSnapshot> inactiveCurrentClaimables(
            String currentCycleId,
            Set<String> activeDefinitionIds,
            List<ChallengeProgressSnapshot> claimable
    ) {
        Objects.requireNonNull(currentCycleId, "currentCycleId");
        return claimable.stream()
                .filter(ChallengeProgressSnapshot::ready)
                .filter(progress -> progress.cycleId().equals(currentCycleId))
                .filter(progress -> !activeDefinitionIds.contains(
                        progress.definitionId()))
                .sorted(Comparator.comparing(
                        ChallengeProgressSnapshot::definitionId))
                .toList();
    }

    /** Claimable runs retained from earlier cycles, oldest cycle first. */
    static List<ChallengeProgressSnapshot> historicClaimables(
            String currentCycleId,
            List<ChallengeProgressSnapshot> claimable
    ) {
        Objects.requireNonNull(currentCycleId, "currentCycleId");
        return claimable.stream()
                .filter(ChallengeProgressSnapshot::ready)
                .filter(progress -> !progress.cycleId().equals(currentCycleId))
                .sorted(Comparator
                        .comparing(ChallengeProgressSnapshot::cycleId)
                        .thenComparing(ChallengeProgressSnapshot::definitionId))
                .toList();
    }

    /** Today's active entries first, then the retained claimable entries. */
    static List<ChallengeRuntimeView.Entry> combine(
            List<ChallengeRuntimeView.Entry> today,
            List<ChallengeRuntimeView.Entry> inactiveCurrent,
            List<ChallengeRuntimeView.Entry> historic
    ) {
        List<ChallengeRuntimeView.Entry> combined = new ArrayList<>(
                today.size() + inactiveCurrent.size() + historic.size());
        combined.addAll(today);
        combined.addAll(inactiveCurrent);
        combined.addAll(historic);
        return List.copyOf(combined);
    }

    /**
     * Splits the full entry list over {@code slotCount} Challenge slots.
     *
     * @return the entries shown in slot order, and the claimable entries that
     *         did not fit (oldest first), which the unclaimed-rewards button claims
     */
    static Split split(List<ChallengeRuntimeView.Entry> entries, int slotCount) {
        int shown = Math.max(0, Math.min(slotCount, entries.size()));
        List<ChallengeRuntimeView.Entry> displayed =
                List.copyOf(entries.subList(0, shown));
        List<ChallengeRuntimeView.Entry> overflow = entries
                .subList(shown, entries.size())
                .stream()
                .filter(entry -> entry.progress().ready())
                .toList();
        return new Split(displayed, overflow);
    }

    record Split(
            List<ChallengeRuntimeView.Entry> displayed,
            List<ChallengeRuntimeView.Entry> overflowClaimable
    ) {
        Split {
            displayed = List.copyOf(displayed);
            overflowClaimable = List.copyOf(overflowClaimable);
        }
    }
}
