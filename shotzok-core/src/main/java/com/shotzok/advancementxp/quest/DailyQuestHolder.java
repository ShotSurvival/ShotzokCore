package com.shotzok.advancementxp.quest;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

public final class DailyQuestHolder implements InventoryHolder {
    public enum ReturnTarget {
        NONE,
        MENU,
        LEVEL,
        LEVEL_MENU
    }

    private final ReturnTarget returnTarget;
    private Inventory inventory;

    public DailyQuestHolder(boolean returnToMenu) {
        this(returnToMenu ? ReturnTarget.MENU : ReturnTarget.NONE);
    }

    public DailyQuestHolder(ReturnTarget returnTarget) {
        this.returnTarget = returnTarget == null ? ReturnTarget.NONE : returnTarget;
    }

    public boolean returnToMenu() {
        return returnTarget == ReturnTarget.MENU;
    }

    public boolean returnToLevel() {
        return returnTarget == ReturnTarget.LEVEL || returnTarget == ReturnTarget.LEVEL_MENU;
    }

    public ReturnTarget returnTarget() {
        return returnTarget;
    }

    public void setInventory(Inventory inventory) {
        this.inventory = inventory;
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }
}
