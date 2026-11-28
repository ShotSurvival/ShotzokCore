package com.shotzok.reports;

import java.util.HashMap;
import java.util.Map;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.jetbrains.annotations.NotNull;

final class ReportsMenuHolder implements InventoryHolder {
    enum View { LIST, DETAIL }
    private final View view;
    private final String submissionId;
    private final Map<Integer, String> slotIds = new HashMap<>();
    private Inventory inventory;

    ReportsMenuHolder(View view, String submissionId) {
        this.view = view;
        this.submissionId = submissionId;
    }
    View view() { return view; }
    String submissionId() { return submissionId; }
    void inventory(Inventory inventory) { this.inventory = inventory; }
    /** Binds a rendered list slot to the report it displays, so a list that changed since render cannot redirect a click. */
    void bind(int slot, String id) { slotIds.put(slot, id); }
    String idAt(int slot) { return slotIds.get(slot); }
    @Override public @NotNull Inventory getInventory() { return inventory; }
}
