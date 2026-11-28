package com.shotzok.events;

import org.bukkit.GameMode;
import org.bukkit.entity.Player;

/** Durable state needed to return an event spectator without leaking Spectator mode. */
record EventSpectatorSession(
        String eventWorldName,
        EventReturnLocation returnLocation,
        GameMode gameMode,
        boolean allowFlight,
        boolean flying
) {
    EventSpectatorSession {
        eventWorldName = eventWorldName == null ? "" : eventWorldName;
        if (returnLocation == null) {
            throw new IllegalArgumentException("A spectator return location is required");
        }
        gameMode = gameMode == null ? GameMode.SURVIVAL : gameMode;
        flying = allowFlight && flying;
    }

    static EventSpectatorSession capture(
            Player player,
            String eventWorldName,
            EventReturnLocation returnLocation,
            EventPlayerSnapshot.FlightState flight
    ) {
        return new EventSpectatorSession(
                eventWorldName,
                returnLocation,
                player.getGameMode(),
                flight.allowFlight(),
                flight.flying());
    }

    void restoreState(Player player) {
        player.setFlying(false);
        player.setGameMode(gameMode);
        player.setAllowFlight(allowFlight);
        player.setFlying(flying);
        player.setFallDistance(0F);
    }
}
