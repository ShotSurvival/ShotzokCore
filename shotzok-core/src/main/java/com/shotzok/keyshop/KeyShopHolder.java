package com.shotzok.keyshop;

import com.shotzok.core.ui.EconomyUiOrigin;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

public final class KeyShopHolder implements InventoryHolder {
    public enum Screen {
        MAIN,
        FEATURED,
        COLORS,
        SUFFIXES,
        GEAR,
        CONFIRM
    }

    private final Screen screen;
    private final EconomyUiOrigin origin;
    private final Screen previousScreen;
    private final KeyShopCategory category;
    private final String itemId;
    private Inventory inventory;
    /** Set once a confirm screen has spent its one purchase. Main thread only. */
    private boolean purchaseConsumed;

    public KeyShopHolder(Screen screen, boolean returnToMenu) {
        this(screen, returnToMenu ? EconomyUiOrigin.MAIN_MENU : EconomyUiOrigin.DIRECT);
    }

    public KeyShopHolder(Screen screen, EconomyUiOrigin origin) {
        this(screen, origin, null, null, "");
    }

    public KeyShopHolder(Screen screen, EconomyUiOrigin origin, Screen previousScreen, KeyShopCategory category, String itemId) {
        this.screen = screen;
        this.origin = java.util.Objects.requireNonNull(origin);
        this.previousScreen = previousScreen;
        this.category = category;
        this.itemId = itemId == null ? "" : itemId;
    }

    public Screen screen() {
        return screen;
    }

    public boolean returnToMenu() {
        return origin != EconomyUiOrigin.DIRECT;
    }

    public EconomyUiOrigin origin() {
        return origin;
    }

    public Screen previousScreen() {
        return previousScreen;
    }

    public KeyShopCategory category() {
        return category;
    }

    public String itemId() {
        return itemId;
    }

    public boolean purchaseConsumed() {
        return purchaseConsumed;
    }

    public void consumePurchase() {
        this.purchaseConsumed = true;
    }

    public void setInventory(Inventory inventory) {
        this.inventory = inventory;
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }
}
