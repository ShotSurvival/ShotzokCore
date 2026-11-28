package com.shotzok.core;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;

/**
 * The one way homes and spawn move a player to a stored location.
 *
 * <p>A stored destination can sit in a chunk nobody has loaded. A synchronous
 * {@link Player#teleport} loads it on the server thread, which is the tick spike
 * players felt on {@code /home} and {@code /spawn}. Instead:
 *
 * <ul>
 *   <li>{@link #preload} starts {@code getChunkAtAsync} for the destination chunk
 *       when the warmup begins, and holds a plugin ticket (through the shared
 *       {@link ChunkTicketRegistry}) until the warmup ends or is cancelled, so the
 *       countdown hides the load.</li>
 *   <li>{@link #teleport} moves with {@link Player#teleportAsync}, which never
 *       loads a chunk on the server thread even if the preload lost the race.
 *       The result is reported once, on the server thread; only a confirmed
 *       {@code true} is success, and an exception is a failure.</li>
 * </ul>
 *
 * <p>Between the call and its result the player is "in flight": callers refuse a
 * second teleport, exactly as the synchronous path did by setting the cooldown
 * in the same tick. Each module owns its own instance.
 */
public final class DestinationTeleport {
    private final ShotzokCorePlugin plugin;
    private final Map<UUID, Object> inFlight = new HashMap<>();

    public DestinationTeleport(ShotzokCorePlugin plugin) {
        this.plugin = plugin;
    }

    /**
     * Begins loading the destination chunk off the server thread. The returned
     * handle must be released on every path; releasing twice is harmless.
     */
    public Preload preload(Location destination) {
        Preload preload = new Preload(plugin.chunkTickets());
        World world = destination == null ? null : destination.getWorld();
        if (world == null) {
            preload.released = true;
            return preload;
        }
        int chunkX = destination.getBlockX() >> 4;
        int chunkZ = destination.getBlockZ() >> 4;
        try {
            CompletableFuture<?> load = world.getChunkAtAsync(chunkX, chunkZ, true);
            load.whenComplete((chunk, failure) -> onMain(() -> {
                if (preload.released || failure != null || chunk == null || !plugin.isEnabled()) {
                    return;
                }
                plugin.chunkTickets().retain(world, chunkX, chunkZ, preload);
            }));
        } catch (RuntimeException failure) {
            // Preloading is only an optimisation; teleportAsync still loads off-thread.
            preload.released = true;
        }
        return preload;
    }

    /** True while an asynchronous teleport for this player has not reported yet. */
    public boolean inFlight(UUID uuid) {
        return inFlight.containsKey(uuid);
    }

    /** Forgets a player's in-flight marker (quit); a late result still reports. */
    public void forget(UUID uuid) {
        inFlight.remove(uuid);
    }

    /**
     * Teleports without loading chunks on the server thread. {@code result}
     * receives {@code true} only when Paper confirmed the move; the preload (if
     * any) is released before it runs.
     */
    public void teleport(Player player, Location destination, Preload preload, Consumer<Boolean> result) {
        UUID uuid = player.getUniqueId();
        Object token = new Object();
        inFlight.put(uuid, token);
        CompletableFuture<Boolean> future;
        try {
            future = player.teleportAsync(destination);
        } catch (RuntimeException failure) {
            future = CompletableFuture.failedFuture(failure);
        }
        if (future == null) {
            future = CompletableFuture.completedFuture(false);
        }
        future.whenComplete((moved, failure) -> onMain(() -> {
            inFlight.remove(uuid, token);
            if (preload != null) {
                preload.release();
            }
            if (failure != null) {
                plugin.getLogger().log(Level.WARNING,
                        "Teleport of " + player.getName() + " failed.", failure);
            }
            result.accept(failure == null && Boolean.TRUE.equals(moved));
        }));
    }

    private void onMain(Runnable action) {
        if (Bukkit.isPrimaryThread()) {
            action.run();
        } else if (plugin.isEnabled()) {
            plugin.getServer().getScheduler().runTask(plugin, action);
        }
    }

    /** A warmup's hold on its destination chunk. Main thread only. */
    public static final class Preload {
        private final ChunkTicketRegistry tickets;
        private boolean released;

        private Preload(ChunkTicketRegistry tickets) {
            this.tickets = tickets;
        }

        public void release() {
            if (released) {
                return;
            }
            released = true;
            tickets.release(this);
        }
    }
}
