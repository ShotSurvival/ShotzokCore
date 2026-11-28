package com.shotzok.events;

import java.util.List;
import org.bukkit.Material;
import org.bukkit.block.Biome;

record EventWorldTheme(String id, String displayName, int baseY, Biome biome, List<Layer> layers) {
    EventWorldTheme {
        layers = List.copyOf(layers);
        if (layers.isEmpty()) throw new IllegalArgumentException("World theme has no layers");
    }

    int surfaceY() {
        return baseY + layers.stream().mapToInt(Layer::height).sum() - 1;
    }

    record Layer(Material material, int height) {
        Layer {
            if (material == null) throw new IllegalArgumentException("World layer material is required");
            if (height < 1) throw new IllegalArgumentException("World layer height must be positive");
        }
    }
}
