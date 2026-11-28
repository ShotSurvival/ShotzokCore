package com.shotzok.events;

import java.util.LinkedHashMap;
import java.util.Map;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.world.ChunkLoadEvent;

/** Main-thread bounded edits; never loads chunks or touches a non-event world. */
final class EventGroundController implements Listener {
    private static final class Work {
        final int x, z;
        int y, column;
        Work(Chunk chunk, int surface) { x = chunk.getX(); z = chunk.getZ(); y = surface; }
    }
    private World world;
    private EventChunkGenerator generator;
    private final Map<Long, Work> pending = new LinkedHashMap<>();
    // Layers above this Y are already air in the saved chunk; a reload resumes here instead of the original surface.
    private final Map<Long, Integer> cleared = new java.util.HashMap<>();

    void attach(World world) {
        clear();
        if (world != null && world.getGenerator() instanceof EventChunkGenerator eventGenerator) {
            this.world = world;
            this.generator = eventGenerator;
        }
    }

    int remove(int layers) {
        if (generator == null || generator.bedrockY() == Integer.MIN_VALUE) return -1;
        int old = generator.surfaceY();
        generator.lowerSurface((int) Math.max((long) generator.bedrockY(), (long) old - layers));
        for (Chunk chunk : world.getLoadedChunks()) enqueue(chunk);
        return old - generator.surfaceY();
    }

    int surfaceY() { return generator == null ? 0 : generator.surfaceY(); }
    int remainingLayers() { return generator == null ? 0 : generator.surfaceY() - generator.bedrockY(); }

    @EventHandler
    public void onLoad(ChunkLoadEvent event) {
        if (world != null && event.getWorld().equals(world)) enqueue(event.getChunk());
    }

    private void enqueue(Chunk chunk) {
        if (generator.surfaceY() >= generator.originalSurfaceY()) return;
        long key = key(chunk.getX(), chunk.getZ());
        int start = cleared.getOrDefault(key, generator.originalSurfaceY());
        if (start > generator.surfaceY()) pending.putIfAbsent(key, new Work(chunk, start));
    }

    void tick(int budget) {
        if (world == null) return;
        var iterator = pending.entrySet().iterator();
        while (budget > 0 && iterator.hasNext()) {
            var entry = iterator.next();
            Work work = entry.getValue();
            // The layer at work.y may be half done, so a reload redoes that one layer only.
            if (!world.isChunkLoaded(work.x, work.z)) { cleared.put(entry.getKey(), work.y); iterator.remove(); continue; }
            while (budget > 0 && work.y > generator.surfaceY()) {
                var block = world.getBlockAt((work.x << 4) + (work.column & 15), work.y,
                        (work.z << 4) + (work.column >> 4));
                if (block.getType() != Material.BEDROCK && !block.getType().isAir()) block.setType(Material.AIR, false);
                budget--;
                if (++work.column == 256) { work.column = 0; work.y--; }
            }
            if (work.y <= generator.surfaceY()) { cleared.put(entry.getKey(), work.y); iterator.remove(); }
        }
    }

    boolean busy() { return !pending.isEmpty(); }
    void clear() { pending.clear(); cleared.clear(); world = null; generator = null; }
    private static long key(int x, int z) { return ((long) x << 32) | (z & 0xffffffffL); }
}
