package com.shotzok.economy.sell;

import java.util.List;
import java.util.Objects;
import org.bukkit.Material;

public record SellHistoryButton(Material material, String name, List<String> lore) {
    public SellHistoryButton {
        Objects.requireNonNull(material, "material");
        name = Objects.requireNonNull(name, "name");
        lore = List.copyOf(Objects.requireNonNull(lore, "lore"));
    }
}
