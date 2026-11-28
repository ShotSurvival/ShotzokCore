package com.shotzok.homes;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import java.util.UUID;

public final class HomeMenuHolder implements InventoryHolder {
    public enum Type {
        LIST,
        DETAIL,
        DELETE_CONFIRM,
        ADMIN_LIST
    }

    private final Type type;
    private final int slot;
    private final UUID ownerUuid;
    private final String ownerName;
    private Inventory inventory;

    public HomeMenuHolder(Type type, int slot) {
        this(type, slot, null, "");
    }

    public HomeMenuHolder(Type type, int slot, UUID ownerUuid, String ownerName) {
        this.type = type;
        this.slot = slot;
        this.ownerUuid = ownerUuid;
        this.ownerName = ownerName == null ? "" : ownerName;
    }

    public Type type() {
        return type;
    }

    public int slot() {
        return slot;
    }

    public UUID ownerUuid() {
        return ownerUuid;
    }

    public String ownerName() {
        return ownerName;
    }

    public void setInventory(Inventory inventory) {
        this.inventory = inventory;
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }
}
