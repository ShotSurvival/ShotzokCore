package com.shotzok.tpa;

import java.util.UUID;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.jetbrains.annotations.NotNull;

final class TpaMenuHolder implements InventoryHolder {
    enum Stage {
        OUTGOING,
        INCOMING
    }

    private final Stage stage;
    private final UUID otherPlayer;
    private final TpaType type;
    private final UUID requestId;
    private final String safetyReasonKey;
    private Inventory inventory;

    TpaMenuHolder(Stage stage, UUID otherPlayer, TpaType type, UUID requestId, String safetyReasonKey) {
        this.stage = stage;
        this.otherPlayer = otherPlayer;
        this.type = type;
        this.requestId = requestId;
        this.safetyReasonKey = safetyReasonKey;
    }

    Stage stage() {
        return stage;
    }

    UUID otherPlayer() {
        return otherPlayer;
    }

    TpaType type() {
        return type;
    }

    UUID requestId() {
        return requestId;
    }

    String safetyReasonKey() {
        return safetyReasonKey;
    }

    void setInventory(Inventory inventory) {
        this.inventory = inventory;
    }

    @Override
    public @NotNull Inventory getInventory() {
        return inventory;
    }
}
