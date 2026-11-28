package com.shotzok.economy.sell;

import java.util.*;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.bukkit.World;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class ChestChunkSaverTest {
    private static final UUID WORLD = UUID.randomUUID();
    private final World world = mock(World.class);
    private final List<World> worldSaves = new ArrayList<>();
    private final List<LogRecord> logs = new ArrayList<>();
    private final Logger logger = logger();

    @Test void aChestIsSavedAsItsOwnChunksNotTheWorld() {
        assertEquals(List.of(new ChestChunkSaver.ChunkPos(0, 1)), ChestChunkSaver.chunks(List.of(at(3, 17))));
        // Double chest inside one chunk: one save.
        assertEquals(List.of(new ChestChunkSaver.ChunkPos(0, 0)), ChestChunkSaver.chunks(List.of(at(14, 5), at(15, 5))));
        // Double chest across a chunk border: both chunks.
        assertEquals(List.of(new ChestChunkSaver.ChunkPos(0, 0), new ChestChunkSaver.ChunkPos(1, 0)),
                ChestChunkSaver.chunks(List.of(at(15, 5), at(16, 5))));
        // Negative coordinates floor like Minecraft's chunk coordinates.
        assertEquals(List.of(new ChestChunkSaver.ChunkPos(-1, -1), new ChestChunkSaver.ChunkPos(-2, -1)),
                ChestChunkSaver.chunks(List.of(at(-16, -1), at(-17, -1))));
    }

    @Test void thePerChunkPathNeverSavesTheWholeWorld() {
        List<String> saved = new ArrayList<>();
        var saver = new ChestChunkSaver((w, x, z) -> saved.add(x + "," + z), worldSaves::add, logger);
        assertTrue(saver.save(world, ChestChunkSaver.chunks(List.of(at(15, 5), at(16, 5)))));
        assertEquals(List.of("0,0", "1,0"), saved);
        assertTrue(worldSaves.isEmpty());
        assertTrue(logs.isEmpty());
    }

    @Test void anUnloadedHolderFallsBackToTheOldWholeWorldSave() {
        var saver = new ChestChunkSaver((w, x, z) -> false, worldSaves::add, logger);
        assertFalse(saver.save(world, List.of(new ChestChunkSaver.ChunkPos(0, 0))));
        assertEquals(List.of(world), worldSaves);
        assertEquals(1, logs.size());
    }

    @Test void aFailingPerChunkSaveFallsBackEveryTimeButWarnsOnce() {
        int[] calls = {0};
        var saver = new ChestChunkSaver((w, x, z) -> {
            calls[0]++;
            throw new NoSuchMethodException("moonrise$getChunkTaskScheduler");
        }, worldSaves::add, logger);
        var chunks = List.of(new ChestChunkSaver.ChunkPos(0, 0), new ChestChunkSaver.ChunkPos(1, 0));
        assertFalse(saver.save(world, chunks));
        assertFalse(saver.save(world, chunks));
        assertEquals(2, calls[0], "stops at the first failed chunk; the world save covers the rest");
        assertEquals(List.of(world, world), worldSaves, "exactly one world save per batch, never zero");
        assertEquals(1, logs.size());
        assertInstanceOf(NoSuchMethodException.class, logs.getFirst().getThrown());
    }

    @Test void noChunksMeansNoProofCanBeClaimedWithoutAWorldSave() {
        var saver = new ChestChunkSaver((w, x, z) -> fail("no chunk to save"), worldSaves::add, logger);
        assertFalse(saver.save(world, List.of()));
        assertEquals(List.of(world), worldSaves);
    }

    @Test void moonriseHolderSaveIsReachedThroughTheServerShape() throws Exception {
        var craft = new FakeCraftWorld();
        var saves = new ChestChunkSaver.MoonriseChunkSave();
        assertTrue(saves.save(craft, -3, 7));
        assertTrue(saves.save(craft, 4, 4));
        assertEquals(List.of("-3,7,false", "4,4,false"), craft.level.scheduler.chunkHolderManager.saved,
                "the same non-shutdown holder save World#save runs for every loaded chunk");
        craft.level.scheduler.chunkHolderManager.loaded = false;
        assertFalse(saves.save(craft, 0, 0), "an unloaded chunk cannot be requested");
    }

    @Test void aMissingInternalDisablesThePerChunkPathForGood() {
        var saves = new ChestChunkSaver.MoonriseChunkSave();
        assertThrows(NoSuchMethodException.class, () -> saves.save(new Object(), 0, 0));
        assertThrows(NoSuchMethodException.class, () -> saves.save(new FakeCraftWorld(), 0, 0));
    }

    @Test void aFailedServerSaveDoesNotDisableLaterBatches() throws Exception {
        var craft = new FakeCraftWorld();
        var saves = new ChestChunkSaver.MoonriseChunkSave();
        craft.level.scheduler.chunkHolderManager.failing = true;
        assertThrows(java.lang.reflect.InvocationTargetException.class, () -> saves.save(craft, 0, 0));
        craft.level.scheduler.chunkHolderManager.failing = false;
        assertTrue(saves.save(craft, 0, 0));
    }

    private static ChestSalePlan.Position at(int x, int z) { return new ChestSalePlan.Position(WORLD, x, 64, z); }

    private Logger logger() {
        Logger result = Logger.getAnonymousLogger();
        result.setUseParentHandlers(false);
        result.addHandler(new Handler() {
            @Override public void publish(LogRecord record) { logs.add(record); }
            @Override public void flush() { }
            @Override public void close() { }
        });
        return result;
    }

    public static final class FakeCraftWorld {
        final FakeLevel level = new FakeLevel();
        public FakeLevel getHandle() { return level; }
    }
    public static final class FakeLevel {
        final FakeScheduler scheduler = new FakeScheduler();
        public FakeScheduler moonrise$getChunkTaskScheduler() { return scheduler; }
    }
    public static final class FakeScheduler {
        public final FakeManager chunkHolderManager = new FakeManager();
    }
    public static final class FakeManager {
        final List<String> saved = new ArrayList<>();
        boolean loaded = true;
        boolean failing;
        public FakeHolder getChunkHolder(int x, int z) { return loaded ? new FakeHolder(this, x, z) : null; }
    }
    public static final class FakeHolder {
        private final FakeManager manager;
        private final int x, z;
        FakeHolder(FakeManager manager, int x, int z) { this.manager = manager; this.x = x; this.z = z; }
        public Object save(boolean shutdown) {
            if (manager.failing) throw new IllegalStateException("Cannot save data off-main");
            manager.saved.add(x + "," + z + "," + shutdown);
            return null;
        }
    }
}
