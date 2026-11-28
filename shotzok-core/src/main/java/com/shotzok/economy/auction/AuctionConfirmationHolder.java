package com.shotzok.economy.auction;

import java.util.Objects;
import java.util.UUID;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

public final class AuctionConfirmationHolder implements InventoryHolder {
    private final UUID sessionId;
    private Inventory inventory;

    AuctionConfirmationHolder(UUID sessionId) {
        this.sessionId = Objects.requireNonNull(sessionId, "sessionId");
    }

    UUID sessionId() {
        return sessionId;
    }

    void attach(Inventory inventory) {
        if (this.inventory != null) {
            throw new IllegalStateException("Auction confirmation inventory is already attached.");
        }
        this.inventory = Objects.requireNonNull(inventory, "inventory");
    }

    @Override
    public Inventory getInventory() {
        return Objects.requireNonNull(inventory, "Auction inventory is not attached.");
    }
}
