package com.shotzok.events;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.util.List;
import java.util.Random;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.generator.WorldInfo;
import org.junit.jupiter.api.Test;

class EventGroundControllerTest {
    @Test void loadedChunkEditsRespectBudgetAndNewChunksStayAtBedrock() {
        EventChunkGenerator generator = new EventChunkGenerator(new EventWorldTheme("test", "Test", 0, null,
                List.of(new EventWorldTheme.Layer(Material.BEDROCK, 1), new EventWorldTheme.Layer(Material.STONE, 2))));
        World world = mock(World.class);
        Chunk chunk = mock(Chunk.class);
        when(world.getGenerator()).thenReturn(generator);
        when(world.getLoadedChunks()).thenReturn(new Chunk[] {chunk});
        when(world.isChunkLoaded(0, 0)).thenReturn(true);
        Block stone = mock(Block.class);
        when(stone.getType()).thenReturn(Material.STONE);
        when(world.getBlockAt(anyInt(), anyInt(), anyInt())).thenReturn(stone);
        EventGroundController controller = new EventGroundController();
        controller.attach(world);
        assertEquals(2, controller.remove(Integer.MAX_VALUE));
        controller.tick(128);
        verify(stone, times(128)).setType(Material.AIR, false);
        assertTrue(controller.busy());
        controller.tick(384);
        assertFalse(controller.busy());
        verify(world, never()).getBlockAt(anyInt(), eq(0), anyInt());
        verify(world, never()).getChunkAt(anyInt(), anyInt());

        ChunkGenerator.ChunkData data = mock(ChunkGenerator.ChunkData.class);
        when(data.getMinHeight()).thenReturn(-64); when(data.getMaxHeight()).thenReturn(320);
        generator.generateNoise(mock(WorldInfo.class), new Random(), 20, 20, data);
        verify(data).setRegion(0, 0, 0, 16, 1, 16, Material.BEDROCK);
        verify(data, never()).setRegion(anyInt(), anyInt(), anyInt(), anyInt(), anyInt(), anyInt(), eq(Material.STONE));
        controller.clear();
        assertEquals(-1, controller.remove(1));
    }

    @Test void aThemeWithoutBedrockAndUnloadedChunksAreNeverDestructivelyLoaded() {
        EventChunkGenerator generator = new EventChunkGenerator(new EventWorldTheme("test", "Test", 0, null,
                List.of(new EventWorldTheme.Layer(Material.STONE, 2))));
        World world = mock(World.class);
        when(world.getGenerator()).thenReturn(generator);
        EventGroundController controller = new EventGroundController();
        controller.attach(world);
        assertEquals(-1, controller.remove(100));
        verify(world, never()).getLoadedChunks();
        verify(world, never()).getBlockAt(anyInt(), anyInt(), anyInt());
    }
}
