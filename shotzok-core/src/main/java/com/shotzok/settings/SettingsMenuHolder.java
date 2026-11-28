package com.shotzok.settings;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

public final class SettingsMenuHolder implements InventoryHolder {
    private final String category;
    private final boolean returnToMenu;
    private Inventory inventory;

    public SettingsMenuHolder() {
        this("", false);
    }

    public SettingsMenuHolder(String category, boolean returnToMenu) {
        this.category = category == null ? "" : category;
        this.returnToMenu = returnToMenu;
    }

    public String category() {
        return category;
    }

    public boolean returnToMenu() {
        return returnToMenu;
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }

    public void setInventory(Inventory inventory) {
        this.inventory = inventory;
    }
}
