package com.shotzok.events;

import java.util.List;
import org.bukkit.block.Biome;
import org.bukkit.generator.BiomeProvider;
import org.bukkit.generator.WorldInfo;
import org.jetbrains.annotations.NotNull;

final class EventBiomeProvider extends BiomeProvider {
    private final Biome biome;
    private final List<Biome> biomes;

    EventBiomeProvider(Biome biome) {
        this.biome = biome;
        this.biomes = List.of(biome);
    }

    @Override
    public @NotNull Biome getBiome(@NotNull WorldInfo worldInfo, int x, int y, int z) {
        return biome;
    }

    @Override
    public @NotNull List<Biome> getBiomes(@NotNull WorldInfo worldInfo) {
        return biomes;
    }
}
