package com.shotzok.economy.sell;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.*;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.World;

/**
 * Requests a save of exactly the chunks that hold a Sell Axe chest, instead
 * of the whole world. Main thread only.
 *
 * <p>Bukkit has no single-chunk save. {@code World#save(false)} on Paper's
 * chunk system (Moonrise) is a loop over every loaded chunk holder calling
 * {@code NewChunkHolder#save(false)}: each dirty chunk is snapshotted on the
 * main thread and written to its region file by the chunk I/O threads. Running
 * that whole loop for one chest stalled every player. This class makes the
 * very same per-holder call for only the chest's chunk(s), so the chest's
 * region-file write is produced by the same code as before and the
 * {@link ChestSaveVerifier} proof is unchanged.
 *
 * <p>The Moonrise types are internal, so they are reached reflectively
 * without naming any {@code net.minecraft} class (no plugin remapping is
 * involved) and resolved once. When the shape is absent (another server
 * implementation or a changed internal) or a call fails, the caller falls back
 * to the old whole-world save for that batch: slower, never less safe.
 */
final class ChestChunkSaver {
    record ChunkPos(int x, int z) { }

    /** Saves one loaded chunk; false when this chunk could not be requested. */
    @FunctionalInterface
    interface ChunkSave { boolean save(World world, int chunkX, int chunkZ) throws Exception; }

    private final ChunkSave chunkSave;
    private final Consumer<World> worldSave;
    private final Logger logger;
    private boolean warned;

    ChestChunkSaver(ChunkSave chunkSave, Consumer<World> worldSave, Logger logger) {
        this.chunkSave = chunkSave; this.worldSave = worldSave; this.logger = logger;
    }

    static ChestChunkSaver create(Logger logger) {
        return new ChestChunkSaver(new MoonriseChunkSave()::save, world -> world.save(false), logger);
    }

    /** Distinct chunks of a single or double chest, in position order. */
    static List<ChunkPos> chunks(List<ChestSalePlan.Position> positions) {
        Set<ChunkPos> chunks = new LinkedHashSet<>();
        for (var p : positions) chunks.add(new ChunkPos(p.x() >> 4, p.z() >> 4));
        return List.copyOf(chunks);
    }

    /**
     * Requests the save of every given chunk. If any of them cannot be
     * requested individually, the whole world is saved instead, exactly as
     * before this class existed. Returns true when the per-chunk path was used.
     */
    boolean save(World world, List<ChunkPos> chunks) {
        boolean requested = !chunks.isEmpty();
        for (ChunkPos chunk : chunks) {
            try {
                requested = chunkSave.save(world, chunk.x(), chunk.z());
                if (!requested) warn("chunk " + chunk + " has no loaded chunk holder", null);
            } catch (Exception | LinkageError failure) {
                requested = false;
                warn("the per-chunk save could not be requested", failure);
            }
            if (!requested) break;
        }
        if (!requested) worldSave.accept(world);
        return requested;
    }

    private void warn(String reason, Throwable failure) {
        if (warned) return;
        warned = true;
        logger.log(Level.WARNING, "Sell Axe: " + reason + "; falling back to a whole-world save for chest"
                + " proofs (correct, but it stalls the server while it runs). Further fallbacks are not logged.",
                failure);
    }

    /**
     * {@code CraftWorld#getHandle()} -> {@code ServerLevel#moonrise$getChunkTaskScheduler()}
     * -> {@code .chunkHolderManager} -> {@code getChunkHolder(int, int)} -> {@code save(false)}.
     * Resolved against the first world and cached; a missing member throws and
     * the caller falls back. A null holder (chunk not loaded) returns false.
     */
    static final class MoonriseChunkSave {
        private Method handle;
        private Method scheduler;
        private Field manager;
        private Method holder;
        private Method save;
        private boolean unavailable;

        boolean save(Object craftWorld, int chunkX, int chunkZ) throws ReflectiveOperationException {
            if (unavailable) throw new NoSuchMethodException("Moonrise chunk holder save");
            try {
                if (handle == null) handle = craftWorld.getClass().getMethod("getHandle");
                Object level = handle.invoke(craftWorld);
                if (scheduler == null) scheduler = level.getClass().getMethod("moonrise$getChunkTaskScheduler");
                Object tasks = scheduler.invoke(level);
                if (manager == null) manager = tasks.getClass().getField("chunkHolderManager");
                Object holders = manager.get(tasks);
                if (holder == null) holder = holders.getClass().getMethod("getChunkHolder", int.class, int.class);
                Object chunk = holder.invoke(holders, chunkX, chunkZ);
                if (chunk == null) return false;
                if (save == null) save = chunk.getClass().getMethod("save", boolean.class);
                // null SaveStat means nothing was dirty; World#save would not have written it either.
                save.invoke(chunk, false);
                return true;
            } catch (NoSuchMethodException | NoSuchFieldException | IllegalAccessException | ClassCastException
                     | NullPointerException | IllegalArgumentException missing) {
                unavailable = true;
                throw missing instanceof ReflectiveOperationException reflective ? reflective
                        : new NoSuchMethodException("Moonrise chunk holder save: " + missing);
            } catch (InvocationTargetException failed) {
                // The server's own save failed for this call; do not disable the path for later batches.
                throw failed;
            }
        }
    }
}
