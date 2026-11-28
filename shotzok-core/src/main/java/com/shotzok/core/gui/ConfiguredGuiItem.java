package com.shotzok.core.gui;

import com.shotzok.core.text.ConfiguredLore;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;

/** Validated common fields for a configured GUI item. */
public record ConfiguredGuiItem(
        int slot,
        Material material,
        String name,
        List<String> lore
) {
    public ConfiguredGuiItem {
        material = Objects.requireNonNull(material, "material");
        name = Objects.requireNonNull(name, "name");
        lore = List.copyOf(Objects.requireNonNull(lore, "lore"));
    }

    public List<Component> renderedLore(Map<String, String> literalPlaceholders) {
        return ConfiguredLore.renderItems(lore, literalPlaceholders);
    }
}
