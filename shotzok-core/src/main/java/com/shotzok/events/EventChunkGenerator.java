package com.shotzok.events;

import java.util.Random;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.generator.WorldInfo;
import org.jetbrains.annotations.NotNull;

final class EventChunkGenerator extends ChunkGenerator {
    private final EventWorldTheme theme;
    private volatile int surfaceY;

    EventChunkGenerator(EventWorldTheme theme) {
        this.theme = theme;
        this.surfaceY = theme.surfaceY();
    }

    int surfaceY() { return surfaceY; }
    int originalSurfaceY() { return theme.surfaceY(); }
    int bedrockY() {
        int y = theme.baseY();
        int bedrock = Integer.MIN_VALUE;
        for (EventWorldTheme.Layer layer : theme.layers()) {
            if (layer.material() == org.bukkit.Material.BEDROCK) bedrock = y + layer.height() - 1;
            y += layer.height();
        }
        return bedrock;
    }
    void lowerSurface(int target) { surfaceY = Math.max(bedrockY(), Math.min(surfaceY, target)); }

    @Override
    public void generateNoise(@NotNull WorldInfo worldInfo, @NotNull Random random, int chunkX, int chunkZ,
                              @NotNull ChunkData chunkData) {
        int currentY = theme.baseY();
        for (EventWorldTheme.Layer layer : theme.layers()) {
            int layerTop = currentY + layer.height();
            int from = Math.max(currentY, chunkData.getMinHeight());
            int to = Math.min(layerTop, Math.min(chunkData.getMaxHeight(), surfaceY + 1));
            if (to > from) {
                chunkData.setRegion(0, from, 0, 16, to, 16, layer.material());
            }
            currentY = layerTop;
            if (currentY >= chunkData.getMaxHeight()) break;
        }
    }

    @Override
    public int getBaseHeight(@NotNull WorldInfo worldInfo, @NotNull Random random, int x, int z,
                             @NotNull HeightMap heightMap) {
        return surfaceY + 1;
    }

    @Override
    public Location getFixedSpawnLocation(@NotNull World world, @NotNull Random random) {
        return new Location(world, 0.5D, surfaceY + 1D, 0.5D);
    }

    @Override
    public boolean canSpawn(@NotNull World world, int x, int z) {
        return true;
    }

    @Override
    public boolean shouldGenerateNoise() { return false; }
    @Override
    public boolean shouldGenerateSurface() { return false; }
    @Override
    public boolean shouldGenerateBedrock() { return false; }
    @Override
    public boolean shouldGenerateCaves() { return false; }
    @Override
    public boolean shouldGenerateDecorations() { return false; }
    @Override
    public boolean shouldGenerateMobs() { return false; }
    @Override
    public boolean shouldGenerateStructures() { return false; }
    @Override
    public boolean isParallelCapable() { return true; }
}
