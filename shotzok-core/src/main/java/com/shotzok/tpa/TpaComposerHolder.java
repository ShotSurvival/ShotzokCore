package com.shotzok.tpa;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.jetbrains.annotations.NotNull;

final class TpaComposerHolder implements InventoryHolder {
    private final TpaType type;
    private final int page;
    private final UUID selectedPlayer;
    private final Map<Integer, UUID> playersBySlot = new HashMap<>();
    private Inventory inventory;

    TpaComposerHolder(TpaType type, int page, UUID selectedPlayer) {
        this.type = type;
        this.page = page;
        this.selectedPlayer = selectedPlayer;
    }

    TpaType type() {
        return type;
    }

    int page() {
        return page;
    }

    UUID selectedPlayer() {
        return selectedPlayer;
    }

    Map<Integer, UUID> playersBySlot() {
        return playersBySlot;
    }

    void setInventory(Inventory inventory) {
        this.inventory = inventory;
    }

    @Override
    public @NotNull Inventory getInventory() {
        return inventory;
    }
}
