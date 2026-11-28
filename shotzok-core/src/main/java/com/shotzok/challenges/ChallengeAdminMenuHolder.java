package com.shotzok.challenges;

import java.util.HashMap;
import java.util.Map;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.jetbrains.annotations.NotNull;

final class ChallengeAdminMenuHolder implements InventoryHolder {
    private final int page;
    private final Map<Integer, String> entries = new HashMap<>();
    private Inventory inventory;

    ChallengeAdminMenuHolder(int page) {
        this.page = page;
    }

    int page() {
        return page;
    }

    void bind(int slot, String definitionId) {
        entries.put(slot, definitionId);
    }

    String entry(int slot) {
        return entries.get(slot);
    }

    void setInventory(Inventory inventory) {
        this.inventory = inventory;
    }

    @Override
    public @NotNull Inventory getInventory() {
        return inventory;
    }
}
