package com.shotzok.freekeys;

import java.util.UUID;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.jetbrains.annotations.NotNull;

final class FreeKeysAdminHolder implements InventoryHolder {
    enum Screen {
        OVERVIEW,
        CREATE,
        HISTORY,
        DETAILS,
        CLAIMS,
        CONFIRM_STOP
    }

    private final Screen screen;
    private final int page;
    private final UUID campaignId;
    private Inventory inventory;

    private FreeKeysAdminHolder(Screen screen, int page, UUID campaignId) {
        this.screen = screen;
        this.page = page;
        this.campaignId = campaignId;
    }

    static FreeKeysAdminHolder overview() {
        return new FreeKeysAdminHolder(Screen.OVERVIEW, 0, null);
    }

    static FreeKeysAdminHolder create() {
        return new FreeKeysAdminHolder(Screen.CREATE, 0, null);
    }

    static FreeKeysAdminHolder history(int page) {
        return new FreeKeysAdminHolder(Screen.HISTORY, page, null);
    }

    static FreeKeysAdminHolder details(UUID campaignId) {
        return new FreeKeysAdminHolder(Screen.DETAILS, 0, campaignId);
    }

    static FreeKeysAdminHolder claims(UUID campaignId, int page) {
        return new FreeKeysAdminHolder(Screen.CLAIMS, page, campaignId);
    }

    static FreeKeysAdminHolder confirmStop(UUID campaignId) {
        return new FreeKeysAdminHolder(Screen.CONFIRM_STOP, 0, campaignId);
    }

    Screen screen() {
        return screen;
    }

    int page() {
        return page;
    }

    UUID campaignId() {
        return campaignId;
    }

    void inventory(Inventory inventory) {
        this.inventory = inventory;
    }

    @Override
    public @NotNull Inventory getInventory() {
        return inventory;
    }
}
