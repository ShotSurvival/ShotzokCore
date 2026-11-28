package com.shotzok.killrewards;

import com.shotzok.core.ShotzokCorePlugin;
import org.bukkit.World;
import org.bukkit.entity.Player;

/**
 * The one rule for which player deaths may pay out. PvP kill rewards and bounties
 * both ask here, so an event-world exclusion can never apply to one and not the other.
 */
public final class DeathRewardPolicy {
    private DeathRewardPolicy() { }

    /** Deaths inside a managed event world pay neither kill rewards nor bounties. */
    public static boolean excluded(ShotzokCorePlugin plugin, Player victim) {
        World world = victim.getWorld();
        return world != null && plugin.isEventWorld(world.getName());
    }
}
