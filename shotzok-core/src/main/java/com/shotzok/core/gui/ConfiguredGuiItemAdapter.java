package com.shotzok.core.gui;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;

/** Strict decoder for the common slot/material/name/lore GUI item shape. */
public final class ConfiguredGuiItemAdapter {
    private ConfiguredGuiItemAdapter() {
    }

    public static ConfiguredGuiItem read(
            ConfigurationSection config,
            String path,
            int inventorySize,
            boolean emptyNameAllowed
    ) throws IOException {
        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(path, "path");
        if (inventorySize <= 0 || inventorySize > 54) {
            throw new IllegalArgumentException("inventorySize must be between 1 and 54");
        }
        if (!config.isInt(path + ".slot")) {
            throw new IOException("GUI item slot must be an integer: " + path);
        }
        int slot = config.getInt(path + ".slot");
        if (slot < 0 || slot >= inventorySize) {
            throw new IOException("GUI item slot is outside the inventory: " + path);
        }
        if (!config.isString(path + ".material")) {
            throw new IOException("GUI item material must be text: " + path);
        }
        Material material = Material.matchMaterial(
                config.getString(path + ".material", "")
                        .trim()
                        .toUpperCase(Locale.ROOT));
        if (material == null || !material.isItem() || material.isAir()) {
            throw new IOException("Unknown or unusable GUI item material: " + path);
        }
        if (!config.isString(path + ".name")) {
            throw new IOException("GUI item name must be text: " + path);
        }
        String name = config.getString(path + ".name", "");
        if (!emptyNameAllowed && name.isEmpty()) {
            throw new IOException("GUI item name cannot be empty: " + path);
        }
        Object rawLore = config.get(path + ".lore");
        if (!(rawLore instanceof List<?> values)) {
            throw new IOException("GUI item lore must be a list: " + path);
        }
        List<String> lore = new ArrayList<>();
        for (Object value : values) {
            if (!(value instanceof String line)) {
                throw new IOException("Every GUI lore entry must be text: " + path);
            }
            lore.add(line);
        }
        return new ConfiguredGuiItem(slot, material, name, lore);
    }
}
