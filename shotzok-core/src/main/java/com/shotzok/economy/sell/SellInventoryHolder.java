package com.shotzok.economy.sell;

import java.util.Objects;
import java.util.UUID;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

public final class SellInventoryHolder implements InventoryHolder {
    private final UUID sessionId;
    private Inventory inventory;

    SellInventoryHolder(UUID sessionId) {
        this.sessionId = Objects.requireNonNull(sessionId, "sessionId");
    }

    void attach(Inventory inventory) {
        if (this.inventory != null) {
            throw new IllegalStateException("Sell inventory is already attached.");
        }
        this.inventory = Objects.requireNonNull(inventory, "inventory");
    }

    UUID sessionId() {
        return sessionId;
    }

    @Override
    public Inventory getInventory() {
        return Objects.requireNonNull(inventory, "Sell inventory is not attached.");
    }
}
