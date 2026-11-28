package com.shotzok.core;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.jetbrains.annotations.NotNull;

final class GuideMenuHolder implements InventoryHolder {
    private final boolean returnToMenu;
    private Inventory inventory;

    GuideMenuHolder(boolean returnToMenu) {
        this.returnToMenu = returnToMenu;
    }

    boolean returnToMenu() {
        return returnToMenu;
    }

    void setInventory(Inventory inventory) {
        this.inventory = inventory;
    }

    @Override
    public @NotNull Inventory getInventory() {
        return inventory;
    }
}
