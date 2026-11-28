package com.shotzok.events;

import java.util.Set;
import java.util.UUID;

record TournamentEventContext(
        UUID tournamentId,
        int stage,
        Set<UUID> eligiblePlayers,
        boolean openEnrollment
) {
    TournamentEventContext {
        if (tournamentId == null || stage < 1 || stage > 3) {
            throw new IllegalArgumentException("Invalid tournament event context.");
        }
        eligiblePlayers = Set.copyOf(
                eligiblePlayers == null ? Set.of() : eligiblePlayers);
        if (!openEnrollment && eligiblePlayers.isEmpty()) {
            throw new IllegalArgumentException(
                    "Restricted tournament stage requires eligible players.");
        }
    }

    boolean allows(UUID playerId) {
        return openEnrollment || eligiblePlayers.contains(playerId);
    }

    int minimumPlayers() {
        return stage == 1 ? 3 : 2;
    }

    int maximumPlayers(EventPreset preset) {
        return openEnrollment
                ? preset.maximumPlayers()
                : eligiblePlayers.size();
    }

    boolean automaticallyEnrollOnlinePlayers() {
        return stage >= 2;
    }
}
