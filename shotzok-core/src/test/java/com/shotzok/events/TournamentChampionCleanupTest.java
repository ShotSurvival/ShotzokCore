package com.shotzok.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.shotzok.core.ShotzokCorePlugin;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TournamentChampionCleanupTest {
    @TempDir
    Path dataFolder;

    private final UUID first = UUID.randomUUID();
    private final UUID second = UUID.randomUUID();
    private final UUID third = UUID.randomUUID();

    @Test
    void heldRestoreOnTheClinchingPointStillCrownsAndClearsTheTournament()
            throws Exception {
        Harness h = new Harness(decidedSession());

        h.manager.eventCleaned(h.finalContext(), false);

        verify(h.module).broadcast(eq("broadcast-tournament-champion"), anyMap());
        verify(h.module, never()).broadcast(
                eq("broadcast-tournament-stage-paused"), anyMap());
        assertFalse(h.manager.hasActive());
        assertFalse(Files.readString(h.tournamentFile()).contains("active"));
    }

    @Test
    void heldRestoreBeforeAChampionStillPausesTheStage() throws Exception {
        TournamentSession undecided = TournamentSession.create(
                        List.of("crystal", "diamond", "mace"), 2)
                .lockRoster(Set.of(first, second, third))
                .completeStage(first)
                .completeStage(second)
                .completeStage(first);
        Harness h = new Harness(undecided);

        h.manager.eventCleaned(h.finalContext(), false);

        verify(h.module).broadcast(
                eq("broadcast-tournament-stage-paused"), anyMap());
        verify(h.module, never()).broadcast(
                eq("broadcast-tournament-champion"), anyMap());
        assertTrue(h.manager.hasActive());
    }

    @Test
    void championIsOnlyAnnouncedOnce() throws Exception {
        Harness h = new Harness(decidedSession());

        h.manager.eventCleaned(h.finalContext(), true);
        h.manager.eventCleaned(h.finalContext(), true);

        verify(h.module, org.mockito.Mockito.times(1)).broadcast(
                eq("broadcast-tournament-champion"), anyMap());
    }

    @Test
    void validationTextComesFromConfigWithTodaysFallbacks() throws Exception {
        Harness h = new Harness(null);
        assertEquals(List.of("three events"), h.manager.validateDraft(null));

        YamlConfiguration config = new YamlConfiguration();
        config.set("text.tournament-errors.three-events", "drie events");
        when(h.module.config()).thenReturn(config);
        assertEquals(List.of("drie events"), h.manager.validateDraft(null));
    }

    private TournamentSession decidedSession() {
        return TournamentSession.create(List.of("crystal", "diamond", "mace"))
                .lockRoster(Set.of(first, second, third))
                .completeStage(first)
                .completeStage(second)
                .completeStage(first);
    }

    private final class Harness {
        final ShotzokEventsPlugin module = mock(ShotzokEventsPlugin.class);
        final TournamentManager manager;
        final TournamentSession session;

        Harness(TournamentSession session) throws Exception {
            this.session = session;
            ShotzokCorePlugin core = mock(ShotzokCorePlugin.class);
            when(core.getDataFolder()).thenReturn(dataFolder.toFile());
            when(core.getLogger()).thenReturn(Logger.getAnonymousLogger());
            when(module.plugin()).thenReturn(core);
            when(module.playerName(any(UUID.class))).thenReturn("Winner");
            manager = new TournamentManager(module);
            if (session != null) {
                Field active = TournamentManager.class.getDeclaredField("active");
                active.setAccessible(true);
                active.set(manager, session);
                Files.createDirectories(tournamentFile().getParent());
                Files.writeString(tournamentFile(), "active:\n  id: "
                        + session.id() + "\n");
            }
        }

        TournamentEventContext finalContext() {
            return new TournamentEventContext(
                    session.id(), 3, Set.of(first, second), false);
        }

        Path tournamentFile() {
            return dataFolder.resolve("data").resolve("events")
                    .resolve("tournament.yml");
        }
    }
}
