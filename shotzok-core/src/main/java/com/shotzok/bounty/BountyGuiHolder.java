package com.shotzok.bounty;

import java.util.Objects;
import java.util.UUID;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

/** Identifies a Bounty inventory and binds it to one session. */
final class BountyGuiHolder implements InventoryHolder {
    private final UUID sessionId;
    private final BountyGuiType type;
    private Inventory inventory;

    BountyGuiHolder(UUID sessionId, BountyGuiType type) {
        this.sessionId = Objects.requireNonNull(sessionId, "sessionId");
        this.type = Objects.requireNonNull(type, "type");
    }

    UUID sessionId() {
        return sessionId;
    }

    BountyGuiType type() {
        return type;
    }

    void attach(Inventory value) {
        if (this.inventory != null) {
            throw new IllegalStateException("Bounty inventory is already attached.");
        }
        this.inventory = Objects.requireNonNull(value, "inventory");
    }

    @Override
    public Inventory getInventory() {
        return Objects.requireNonNull(inventory, "Bounty inventory is not attached.");
    }
}
