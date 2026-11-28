package com.shotzok.challenges;

import java.util.HashMap;
import java.util.Map;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.jetbrains.annotations.NotNull;

final class ChallengeMenuHolder implements InventoryHolder {
    enum BackTarget {
        NONE,
        MENU
    }

    private final BackTarget backTarget;
    private final String cycleId;
    private final Map<Integer, Entry> definitionsBySlot = new HashMap<>();
    private Inventory inventory;

    ChallengeMenuHolder(BackTarget backTarget, String cycleId) {
        this.backTarget = backTarget;
        this.cycleId = java.util.Objects.requireNonNull(cycleId, "cycleId");
    }

    BackTarget backTarget() {
        return backTarget;
    }

    String cycleId() {
        return cycleId;
    }

    void bind(int slot, String cycleId, String definitionId) {
        definitionsBySlot.put(slot, new Entry(cycleId, definitionId, false));
    }

    /** Binds a slot whose every click claims the entry (no pin toggle). */
    void bindClaim(int slot, String cycleId, String definitionId) {
        definitionsBySlot.put(slot, new Entry(cycleId, definitionId, true));
    }

    Entry entry(int slot) {
        return definitionsBySlot.get(slot);
    }

    void setInventory(Inventory inventory) {
        this.inventory = inventory;
    }

    @Override
    public @NotNull Inventory getInventory() {
        return inventory;
    }

    record Entry(String cycleId, String definitionId, boolean claimOnly) {
        Entry {
            java.util.Objects.requireNonNull(cycleId, "cycleId");
            java.util.Objects.requireNonNull(definitionId, "definitionId");
        }
    }
}
