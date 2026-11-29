package com.shotzok.core;

import com.sk89q.worldedit.IncompleteRegionException;
import com.sk89q.worldedit.LocalSession;
import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.regions.Region;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.Player;

/**
 * A player's WorldEdit or FastAsyncWorldEdit selection as plain block
 * coordinates. This is the one place that talks to WorldEdit, which is an
 * optional dependency: this class never mentions a WorldEdit type outside
 * {@link Reader}, so the JVM loads WorldEdit classes only when an
 * administrator actually reads a selection, and a server without WorldEdit
 * still starts every module.
 */
public record WorldEditSelection(String world, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {

    /** Whether WorldEdit or FastAsyncWorldEdit is enabled on this server. */
    public static boolean available(Server server) {
        return server.getPluginManager().isPluginEnabled("FastAsyncWorldEdit")
                || server.getPluginManager().isPluginEnabled("WorldEdit");
    }

    /**
     * The player's current selection, or {@code null} when WorldEdit is not
     * installed, the selection is incomplete, or WorldEdit fails.
     */
    public static WorldEditSelection of(Player player) {
        if (!available(player.getServer())) {
            return null;
        }
        try {
            return Reader.read(player);
        } catch (RuntimeException | LinkageError exception) {
            return null;
        }
    }

    /** Holds every WorldEdit type; loaded only by {@link #of(Player)}. */
    private static final class Reader {
        private static WorldEditSelection read(Player player) {
            try {
                com.sk89q.worldedit.entity.Player actor = BukkitAdapter.adapt(player);
                LocalSession session = WorldEdit.getInstance().getSessionManager().get(actor);
                Region region = session.getSelection(actor.getWorld());
                BlockVector3 min = region.getMinimumPoint();
                BlockVector3 max = region.getMaximumPoint();
                World world = BukkitAdapter.adapt(region.getWorld());
                String worldName = world == null ? player.getWorld().getName() : world.getName();
                return new WorldEditSelection(worldName, min.x(), min.y(), min.z(), max.x(), max.y(), max.z());
            } catch (IncompleteRegionException exception) {
                return null;
            }
        }
    }
}
