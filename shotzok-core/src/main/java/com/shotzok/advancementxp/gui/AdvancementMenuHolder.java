package com.shotzok.advancementxp.gui;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

public final class AdvancementMenuHolder implements InventoryHolder {
    public enum Type {
        LEVEL,
        REBIRTH,
        REBIRTH_CONFIRM,
        LEADERBOARDS,
        TOP
    }

    private final Type type;
    private final int page;
    private final boolean returnToMenu;
    private final boolean returnToLevel;
    private final boolean returnToBoards;
    private final String boardId;
    private Inventory inventory;

    public AdvancementMenuHolder(Type type, int page) {
        this(type, page, false, false, "", false);
    }

    public AdvancementMenuHolder(Type type, int page, boolean returnToMenu) {
        this(type, page, returnToMenu, false, "", false);
    }

    public AdvancementMenuHolder(Type type, int page, boolean returnToMenu, boolean returnToLevel) {
        this(type, page, returnToMenu, returnToLevel, "", false);
    }

    public AdvancementMenuHolder(Type type, int page, boolean returnToMenu, String boardId) {
        this(type, page, returnToMenu, false, boardId, false);
    }

    public AdvancementMenuHolder(Type type, int page, boolean returnToMenu, boolean returnToLevel, String boardId, boolean returnToBoards) {
        this.type = type;
        this.page = Math.max(0, page);
        this.returnToMenu = returnToMenu;
        this.returnToLevel = returnToLevel;
        this.returnToBoards = returnToBoards;
        this.boardId = boardId == null ? "" : boardId;
    }

    public Type type() {
        return type;
    }

    public int page() {
        return page;
    }

    public boolean returnToMenu() {
        return returnToMenu;
    }

    public boolean returnToLevel() {
        return returnToLevel;
    }

    public boolean returnToBoards() {
        return returnToBoards;
    }

    public String boardId() {
        return boardId;
    }

    void setInventory(Inventory inventory) {
        this.inventory = inventory;
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }
}
