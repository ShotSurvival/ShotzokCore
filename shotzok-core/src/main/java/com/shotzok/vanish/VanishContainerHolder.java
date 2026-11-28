package com.shotzok.vanish;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

final class VanishContainerHolder implements InventoryHolder {
    private Inventory inventory;

    void attach(Inventory inventory) {
        this.inventory = inventory;
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }
}
