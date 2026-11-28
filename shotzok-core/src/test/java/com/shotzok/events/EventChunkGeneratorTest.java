package com.shotzok.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Random;
import org.bukkit.Material;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.generator.WorldInfo;
import org.junit.jupiter.api.Test;

class EventChunkGeneratorTest {
    @Test
    void generatesEveryConfiguredLayerAtFullChunkWidth() {
        EventWorldTheme theme = new EventWorldTheme("test", "Test", 0, null, List.of(
                new EventWorldTheme.Layer(Material.BEDROCK, 1),
                new EventWorldTheme.Layer(Material.STONE, 60),
                new EventWorldTheme.Layer(Material.DIRT, 3),
                new EventWorldTheme.Layer(Material.GRASS_BLOCK, 1)));
        ChunkGenerator.ChunkData chunk = mock(ChunkGenerator.ChunkData.class);
        when(chunk.getMinHeight()).thenReturn(-64);
        when(chunk.getMaxHeight()).thenReturn(320);

        new EventChunkGenerator(theme).generateNoise(
                mock(WorldInfo.class), new Random(1L), 0, 0, chunk);

        verify(chunk).setRegion(0, 0, 0, 16, 1, 16, Material.BEDROCK);
        verify(chunk).setRegion(0, 1, 0, 16, 61, 16, Material.STONE);
        verify(chunk).setRegion(0, 61, 0, 16, 64, 16, Material.DIRT);
        verify(chunk).setRegion(0, 64, 0, 16, 65, 16, Material.GRASS_BLOCK);
        assertEquals(64, theme.surfaceY());
    }

    @Test
    void clipsLayersBelowTheWorldMinimumHeight() {
        EventWorldTheme theme = new EventWorldTheme("test", "Test", -70, null, List.of(
                new EventWorldTheme.Layer(Material.STONE, 10),
                new EventWorldTheme.Layer(Material.GRASS_BLOCK, 1)));
        ChunkGenerator.ChunkData chunk = mock(ChunkGenerator.ChunkData.class);
        when(chunk.getMinHeight()).thenReturn(-64);
        when(chunk.getMaxHeight()).thenReturn(320);

        new EventChunkGenerator(theme).generateNoise(
                mock(WorldInfo.class), new Random(1L), 0, 0, chunk);

        verify(chunk).setRegion(0, -64, 0, 16, -60, 16, Material.STONE);
        verify(chunk).setRegion(0, -60, 0, 16, -59, 16, Material.GRASS_BLOCK);
    }
}
