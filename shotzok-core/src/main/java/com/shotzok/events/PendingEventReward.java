package com.shotzok.events;

import java.util.List;
import java.util.UUID;

/**
 * A winner's console commands, already resolved, waiting until that winner's
 * event inventory restore has been verified. Dispatching earlier would hand item
 * rewards to a player whose inventory is about to be replaced by the snapshot.
 *
 * <p>Delivery is at-most-once: the entry is removed from durable runtime storage
 * before any command runs, so a crash can lose a reward but never pay it twice.
 */
record PendingEventReward(
        UUID id,
        UUID playerId,
        String playerName,
        String eventName,
        int place,
        List<String> commands
) {
    PendingEventReward {
        if (id == null || playerId == null) {
            throw new IllegalArgumentException("A pending event reward needs an id and a player");
        }
        playerName = playerName == null ? "" : playerName;
        eventName = eventName == null ? "" : eventName;
        commands = commands == null ? List.of() : List.copyOf(commands);
    }
}
