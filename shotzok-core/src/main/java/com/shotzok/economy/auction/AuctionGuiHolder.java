package com.shotzok.economy.auction;

import java.util.Objects;
import java.util.UUID;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

final class AuctionGuiHolder implements InventoryHolder {
    private final UUID sessionId;
    private final AuctionGuiType type;
    private Inventory inventory;

    AuctionGuiHolder(UUID sessionId, AuctionGuiType type) {
        this.sessionId = Objects.requireNonNull(sessionId, "sessionId");
        this.type = Objects.requireNonNull(type, "type");
    }

    UUID sessionId() {
        return sessionId;
    }

    AuctionGuiType type() {
        return type;
    }

    void attach(Inventory inventory) {
        if (this.inventory != null) {
            throw new IllegalStateException("Auction inventory is already attached.");
        }
        this.inventory = Objects.requireNonNull(inventory, "inventory");
    }

    @Override
    public Inventory getInventory() {
        return Objects.requireNonNull(inventory, "Auction inventory is not attached.");
    }
}
