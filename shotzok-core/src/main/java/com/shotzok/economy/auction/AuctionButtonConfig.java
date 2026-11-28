package com.shotzok.economy.auction;

import java.util.List;
import java.util.Objects;
import org.bukkit.Material;

public record AuctionButtonConfig(
        Material material,
        String name,
        List<String> lore
) {
    public AuctionButtonConfig {
        Objects.requireNonNull(material, "material");
        Objects.requireNonNull(name, "name");
        lore = List.copyOf(Objects.requireNonNull(lore, "lore"));
        if (!material.isItem() || material.isAir() || name.isBlank()
                || lore.size() > 20
                || lore.stream().anyMatch(line -> line == null || line.length() > 512)) {
            throw new IllegalArgumentException("Invalid auction confirmation button.");
        }
    }
}
