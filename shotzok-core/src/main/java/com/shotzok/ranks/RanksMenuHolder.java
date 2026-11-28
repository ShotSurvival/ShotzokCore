package com.shotzok.ranks;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.jetbrains.annotations.NotNull;

final class RanksMenuHolder implements InventoryHolder {
    enum Screen {
        RANKS,
        CREATOR
    }

    enum BackTarget {
        NONE,
        MENU,
        RANKS
    }

    private final Screen screen;
    private final BackTarget backTarget;
    private final boolean ranksReturnToMenu;
    private Inventory inventory;

    RanksMenuHolder(Screen screen, BackTarget backTarget, boolean ranksReturnToMenu) {
        this.screen = screen;
        this.backTarget = backTarget;
        this.ranksReturnToMenu = ranksReturnToMenu;
    }

    Screen screen() {
        return screen;
    }

    BackTarget backTarget() {
        return backTarget;
    }

    boolean ranksReturnToMenu() {
        return ranksReturnToMenu;
    }

    void setInventory(Inventory inventory) {
        this.inventory = inventory;
    }

    @Override
    public @NotNull Inventory getInventory() {
        return inventory;
    }
}
