package com.shotzok.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TournamentStoreTest {
    @Test
    void roundTripsRosterWinnersAndCurrentStage(@TempDir Path folder)
            throws Exception {
        TournamentStore store = new TournamentStore(
                folder.toFile(), Logger.getLogger("TournamentStoreTest"));
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        UUID third = UUID.randomUUID();
        TournamentSession expected = TournamentSession.create(
                        List.of("crystal", "diamond", "mace"), 3)
                .lockRoster(Set.of(first, second, third))
                .completeStage(first)
                .completeStage(second)
                .completeStage(first);

        store.save(expected);
        TournamentSession loaded = store.load().orElseThrow();

        assertEquals(expected, loaded);
        assertEquals(Set.of(first, second), loaded.eligiblePlayers());
        assertEquals(3, loaded.finalFirstTo());
        assertEquals(1, loaded.stageOneFinalWins());
    }

    @Test
    void versionOneStateDefaultsToSingleWinFinal(@TempDir Path folder)
            throws Exception {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        UUID third = UUID.randomUUID();
        Path file = folder.resolve("data/events/tournament.yml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
                version: 1
                active:
                  id: %s
                  preset-ids: [crystal, diamond, mace]
                  stage: 3
                  roster: [%s, %s, %s]
                  stage-one-winner: %s
                  stage-two-winner: %s
                """.formatted(
                        UUID.randomUUID(), first, second, third, first, second),
                StandardCharsets.UTF_8);

        TournamentSession loaded = new TournamentStore(
                folder.toFile(), Logger.getLogger("TournamentStoreTest"))
                .load().orElseThrow();

        assertEquals(1, loaded.finalFirstTo());
        assertEquals(4, loaded.completeStage(first).stage());
    }

    @Test
    void versionOneCompletedStateInfersChampionPoint(@TempDir Path folder)
            throws Exception {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        UUID third = UUID.randomUUID();
        Path file = folder.resolve("data/events/tournament.yml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, """
                version: 1
                active:
                  id: %s
                  preset-ids: [crystal, diamond, mace]
                  stage: 4
                  roster: [%s, %s, %s]
                  stage-one-winner: %s
                  stage-two-winner: %s
                  champion: %s
                """.formatted(
                        UUID.randomUUID(), first, second, third,
                        first, second, second), StandardCharsets.UTF_8);

        TournamentSession loaded = new TournamentStore(
                folder.toFile(), Logger.getLogger("TournamentStoreTest"))
                .load().orElseThrow();

        assertEquals(1, loaded.finalFirstTo());
        assertEquals(1, loaded.stageTwoFinalWins());
        assertEquals(second, loaded.champion());
    }

    @Test
    void malformedStateIsNeverOverwritten(@TempDir Path folder)
            throws Exception {
        Path file = folder.resolve("data/events/tournament.yml");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "active: [broken\n", StandardCharsets.UTF_8);
        TournamentStore store = new TournamentStore(
                folder.toFile(), Logger.getLogger("TournamentStoreTest"));

        assertTrue(store.load().isEmpty());
        assertFalse(store.healthy());
        assertThrows(IOException.class, () -> store.save(null));
        assertEquals("active: [broken\n", Files.readString(file));
    }
}
