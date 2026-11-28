package com.shotzok.challenges;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ChallengeActiveSelectionStoreTest {
    @TempDir
    Path temporaryFolder;

    @Test
    void persistsOrderedUniqueSelectionForCurrentCycle() {
        ChallengeActiveSelectionStore store =
                new ChallengeActiveSelectionStore(temporaryFolder.toFile(), Logger.getAnonymousLogger());

        assertTrue(store.save("2026-07-24", List.of("farming_wheat", "mob_zombies", "farming_wheat")));

        ChallengeActiveSelectionStore reloaded =
                new ChallengeActiveSelectionStore(temporaryFolder.toFile(), Logger.getAnonymousLogger());
        assertEquals(
                List.of("farming_wheat", "mob_zombies"),
                reloaded.selection("2026-07-24").orElseThrow());
    }

    @Test
    void previousCycleOverrideDoesNotAffectNewRecycle() {
        ChallengeActiveSelectionStore store =
                new ChallengeActiveSelectionStore(temporaryFolder.toFile(), Logger.getAnonymousLogger());
        assertTrue(store.save("2026-07-24", List.of("mining_stone")));

        assertTrue(store.selection("2026-07-25").isEmpty());
    }

    @Test
    void emptyOverrideRemainsDistinctFromNoOverride() {
        ChallengeActiveSelectionStore store =
                new ChallengeActiveSelectionStore(temporaryFolder.toFile(), Logger.getAnonymousLogger());
        assertTrue(store.save("2026-07-24", List.of()));

        assertTrue(store.selection("2026-07-24").isPresent());
        assertEquals(List.of(), store.selection("2026-07-24").orElseThrow());
    }
}
