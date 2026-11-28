package com.shotzok.core.gui;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;

/** Shared strict validation for GUI fields with identical runtime semantics. */
public final class GuiConfigValidation {
    private GuiConfigValidation() {
    }

    public static int inventorySize(
            ConfigurationSection config,
            String path
    ) throws IOException {
        if (!config.isInt(path)) {
            throw new IOException("GUI size must be an integer: " + path);
        }
        int size = config.getInt(path);
        if (size < 9 || size > 54 || size % 9 != 0) {
            throw new IOException(
                    "GUI size must be a multiple of 9 from 9 through 54: "
                            + path);
        }
        return size;
    }

    /** Like {@link #slot}, but {@code -1} is accepted and means the item is hidden. */
    public static void slotOrHidden(
            ConfigurationSection config,
            String path,
            int inventorySize
    ) throws IOException {
        if (config.isInt(path) && config.getInt(path) == HIDDEN_SLOT) {
            return;
        }
        slot(config, path, inventorySize);
    }

    /** Slot value that hides an optional GUI item. */
    public static final int HIDDEN_SLOT = -1;

    public static void slot(
            ConfigurationSection config,
            String path,
            int inventorySize
    ) throws IOException {
        if (!config.isInt(path)) {
            throw new IOException("GUI slot must be an integer: " + path);
        }
        int slot = config.getInt(path);
        if (slot < 0 || slot >= inventorySize) {
            throw new IOException("GUI slot is outside the inventory: " + path);
        }
    }

    public static void slots(
            ConfigurationSection config,
            String path,
            int inventorySize
    ) throws IOException {
        Object raw = config.get(path);
        if (!(raw instanceof List<?> values)) {
            throw new IOException("GUI slots must be a list: " + path);
        }
        for (Object value : values) {
            if (!(value instanceof Integer slot)
                    || slot < 0
                    || slot >= inventorySize) {
                throw new IOException(
                        "Every GUI slot must be an in-range integer: " + path);
            }
        }
    }

    public static void material(
            ConfigurationSection config,
            String path
    ) throws IOException {
        if (!config.isString(path)) {
            throw new IOException("GUI material must be text: " + path);
        }
        Material material = Material.matchMaterial(
                config.getString(path, "")
                        .trim()
                        .toUpperCase(Locale.ROOT));
        if (material == null || !material.isItem() || material.isAir()) {
            throw new IOException("Unknown or unusable GUI material: " + path);
        }
    }

    public static void lore(
            ConfigurationSection config,
            String path
    ) throws IOException {
        Object raw = config.get(path);
        if (!(raw instanceof List<?> values)) {
            throw new IOException("GUI lore must be a list: " + path);
        }
        for (Object value : values) {
            if (!(value instanceof String)) {
                throw new IOException(
                        "Every canonical GUI lore entry must be text: " + path);
            }
        }
    }

    public static void item(
            ConfigurationSection config,
            String path
    ) throws IOException {
        if (config.contains(path + ".material")) {
            material(config, path + ".material");
        }
        if (config.contains(path + ".name")
                && !config.isString(path + ".name")) {
            throw new IOException("GUI item name must be text: " + path);
        }
        if (config.contains(path + ".lore")) {
            lore(config, path + ".lore");
        }
    }
}
