package com.shotzok.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TournamentSessionTest {
    @Test
    void threeStagesCarryTheExactRosterAndTwoFinalists() {
        UUID crystalWinner = UUID.randomUUID();
        UUID diamondWinner = UUID.randomUUID();
        UUID third = UUID.randomUUID();
        UUID fourth = UUID.randomUUID();
        TournamentSession session = TournamentSession.create(
                List.of("crystal", "diamond", "mace"));

        session = session.lockRoster(Set.of(
                crystalWinner, diamondWinner, third, fourth));
        assertTrue(session.rosterLocked());
        assertEquals(Set.of(
                crystalWinner, diamondWinner, third, fourth),
                session.eligiblePlayers());

        session = session.completeStage(crystalWinner);
        assertEquals(2, session.stage());
        assertEquals(Set.of(diamondWinner, third, fourth),
                session.eligiblePlayers());
        assertFalse(session.eligiblePlayers().contains(crystalWinner));

        session = session.completeStage(diamondWinner);
        assertEquals(3, session.stage());
        assertEquals(Set.of(crystalWinner, diamondWinner),
                session.eligiblePlayers());

        session = session.completeStage(crystalWinner);
        assertEquals(4, session.stage());
        assertEquals(crystalWinner, session.champion());
        assertTrue(session.eligiblePlayers().isEmpty());
    }

    @Test
    void finalFirstToPersistsPointsUntilTargetIsReached() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        UUID third = UUID.randomUUID();
        TournamentSession session = TournamentSession.create(
                        List.of("crystal", "diamond", "mace"), 3)
                .lockRoster(Set.of(first, second, third))
                .completeStage(first)
                .completeStage(second);

        session = session.completeStage(first);
        assertEquals(3, session.stage());
        assertEquals(1, session.finalWins(first));
        assertEquals(2, session.finalMatchNumber());

        session = session.completeStage(second).completeStage(first);
        assertEquals(3, session.stage());
        assertEquals(2, session.finalWins(first));
        assertEquals(1, session.finalWins(second));
        assertEquals(4, session.finalMatchNumber());

        session = session.completeStage(first);
        assertEquals(4, session.stage());
        assertEquals(first, session.champion());
        assertEquals(3, session.finalWins(first));
        assertEquals(4, session.finalMatchNumber());
    }

    @Test
    void rosterAndWinnerValidationFailClosed() {
        TournamentSession session = TournamentSession.create(
                List.of("one", "two", "three"));
        assertThrows(IllegalArgumentException.class,
                () -> session.lockRoster(Set.of(
                        UUID.randomUUID(), UUID.randomUUID())));

        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        UUID third = UUID.randomUUID();
        TournamentSession locked = session.lockRoster(
                Set.of(first, second, third));
        assertThrows(IllegalArgumentException.class,
                () -> locked.completeStage(UUID.randomUUID()));
    }

    @Test
    void eventContextRestrictsLaterStagesAndAutomaticallyEnrollsFinalists() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        TournamentEventContext secondStage = new TournamentEventContext(
                UUID.randomUUID(), 2, Set.of(first, second), false);
        assertTrue(secondStage.allows(first));
        assertFalse(secondStage.allows(UUID.randomUUID()));
        assertEquals(2, secondStage.minimumPlayers());
        assertTrue(secondStage.automaticallyEnrollOnlinePlayers());

        TournamentEventContext finalStage = new TournamentEventContext(
                UUID.randomUUID(), 3, Set.of(first, second), false);
        assertTrue(finalStage.automaticallyEnrollOnlinePlayers());
    }


    @Test
    void draftFirstToIsBoundedAndResettable() {
        TournamentDraft draft = new TournamentDraft();
        for (int ignored = 0; ignored < 20; ignored++) {
            draft.increaseFinalFirstTo();
        }
        assertEquals(10, draft.finalFirstTo());
        for (int ignored = 0; ignored < 20; ignored++) {
            draft.decreaseFinalFirstTo();
        }
        assertEquals(1, draft.finalFirstTo());
        draft.setFinalFirstTo(7);
        draft.resetFinalFirstTo();
        assertEquals(1, draft.finalFirstTo());
        assertThrows(IllegalArgumentException.class,
                () -> draft.setFinalFirstTo(11));
    }
}
