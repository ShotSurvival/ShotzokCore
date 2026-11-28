package com.shotzok.economy.sell;

import java.util.UUID;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.jetbrains.annotations.NotNull;

final class SellHistoryHolder implements InventoryHolder {
    private final UUID sessionId;
    private Inventory inventory;

    SellHistoryHolder(UUID sessionId) {
        this.sessionId = sessionId;
    }

    UUID sessionId() {
        return sessionId;
    }

    void attach(Inventory inventory) {
        this.inventory = inventory;
    }

    @Override
    public @NotNull Inventory getInventory() {
        return inventory;
    }
}
