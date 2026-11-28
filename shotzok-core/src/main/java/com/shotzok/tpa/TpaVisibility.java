package com.shotzok.tpa;

import org.bukkit.entity.Player;

/**
 * The one rule for whether a TPA participant is reachable by another player.
 *
 * <p>A player the viewer cannot see - a vanished staff member - is treated
 * exactly like an offline one. Anything else lets a player confirm that a
 * hidden player is online, or be pulled to or teleported onto them.
 */
final class TpaVisibility {
    private TpaVisibility() {
    }

    static boolean reachable(Player viewer, Player other) {
        return viewer != null
                && other != null
                && other.isOnline()
                && viewer.canSee(other);
    }
}
