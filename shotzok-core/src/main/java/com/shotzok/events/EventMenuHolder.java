package com.shotzok.events;

import java.util.HashMap;
import java.util.Map;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.jetbrains.annotations.NotNull;

final class EventMenuHolder implements InventoryHolder {
    enum Type {
        ADMIN,
        BUILDER,
        BORDER,
        RULES,
        THEMES,
        KITS,
        KIT_EDITOR,
        SAVED,
        PRESET_ACTIONS,
        REWARDS,
        DELETE_PRESET,
        DELETE_KIT,
        STOP_EVENT,
        TOURNAMENT_BUILDER,
        TOURNAMENT_PRESETS,
        TOURNAMENT_CONTROL,
        CANCEL_TOURNAMENT
    }

    private final Type type;
    private final int page;
    private final String contextId;
    private final boolean selectKit;
    private final Map<Integer, String> entries = new HashMap<>();
    private Inventory inventory;

    EventMenuHolder(Type type) {
        this(type, 0, "", false);
    }

    EventMenuHolder(Type type, int page, String contextId, boolean selectKit) {
        this.type = type;
        this.page = page;
        this.contextId = contextId == null ? "" : contextId;
        this.selectKit = selectKit;
    }

    Type type() { return type; }
    int page() { return page; }
    String contextId() { return contextId; }
    boolean selectKit() { return selectKit; }
    void bind(int slot, String id) { entries.put(slot, id); }
    String entry(int slot) { return entries.get(slot); }
    void setInventory(Inventory inventory) { this.inventory = inventory; }

    @Override
    public @NotNull Inventory getInventory() {
        return inventory;
    }
}
