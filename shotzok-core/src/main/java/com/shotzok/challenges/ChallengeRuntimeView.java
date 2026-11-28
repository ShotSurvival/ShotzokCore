package com.shotzok.challenges;

import com.shotzok.challenges.phase3.ChallengeProgressSnapshot;
import com.shotzok.challenges.sell.SellChallengeDefinition;
import java.util.List;
import java.util.Objects;

/**
 * One player's complete Challenge state for the current cycle.
 *
 * <p>{@link #entries()} is never truncated to the menu size: it holds every
 * active Challenge of today followed by every retained claimable run (see
 * {@link ChallengeViewLayout}). Auto-claim, the pinned scoreboard line and the
 * claim lookup read this full list; only the menu decides what fits.
 */
record ChallengeRuntimeView(
        String cycleId,
        String remaining,
        List<Entry> entries
) {
    ChallengeRuntimeView {
        Objects.requireNonNull(cycleId, "cycleId");
        Objects.requireNonNull(remaining, "remaining");
        entries = List.copyOf(entries);
    }

    /**
     * @param active true for a Challenge in today's active selection; false for
     *               a retained claimable run from an earlier cycle or from a
     *               definition deactivated during the current cycle
     */
    record Entry(
            SellChallengeDefinition definition,
            ChallengeProgressSnapshot progress,
            boolean claimPending,
            boolean active
    ) {
        Entry {
            Objects.requireNonNull(definition, "definition");
            Objects.requireNonNull(progress, "progress");
            if (!definition.id().equals(progress.definitionId())) {
                throw new IllegalArgumentException(
                        "Challenge display/progress definition mismatch.");
            }
        }
    }
}
