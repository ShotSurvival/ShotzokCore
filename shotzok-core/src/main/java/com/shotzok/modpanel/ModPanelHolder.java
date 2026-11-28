package com.shotzok.modpanel;

import java.util.UUID;
import java.util.HashMap;
import java.util.Map;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.jetbrains.annotations.NotNull;

public final class ModPanelHolder implements InventoryHolder {
    public enum Screen {
        PLAYERS,
        PLAYER_ACTIONS,
        REASONS,
        CONFIRM
    }

    public enum PunishmentType {
        BAN,
        MUTE
    }

    private final Screen screen;
    private final int page;
    private final String search;
    private final UUID targetUuid;
    private final PunishmentType punishmentType;
    private final String reason;
    private Inventory inventory;
    private final Map<Integer, Runnable> actions = new HashMap<>();
    private boolean consumed;
    private boolean helper;

    public boolean helper() { return helper; }
    public void helper(boolean helper) { this.helper = helper; }

    public void bind(int slot, Runnable action) { actions.put(slot, action); }
    public void unbind(int slot) { actions.remove(slot); }
    public boolean click(int slot) {
        Runnable action = actions.get(slot);
        if (!consumed && action != null) {
            if (screen == Screen.CONFIRM) consumed = true;
            action.run();
            return true;
        }
        return false;
    }

    private ModPanelHolder(Screen screen, int page, String search, UUID targetUuid, PunishmentType punishmentType, String reason) {
        this.screen = screen;
        this.page = page;
        this.search = search == null ? "" : search;
        this.targetUuid = targetUuid;
        this.punishmentType = punishmentType;
        this.reason = reason == null ? "" : reason;
    }

    public static ModPanelHolder players(int page, String search) {
        return new ModPanelHolder(Screen.PLAYERS, page, search, null, null, "");
    }

    public static ModPanelHolder playerActions(UUID targetUuid) {
        return new ModPanelHolder(Screen.PLAYER_ACTIONS, 0, "", targetUuid, null, "");
    }

    public static ModPanelHolder reasons(UUID targetUuid, PunishmentType punishmentType) {
        return new ModPanelHolder(Screen.REASONS, 0, "", targetUuid, punishmentType, "");
    }

    public static ModPanelHolder confirm(UUID targetUuid, PunishmentType punishmentType, String reason) {
        return new ModPanelHolder(Screen.CONFIRM, 0, "", targetUuid, punishmentType, reason);
    }

    public Screen screen() {
        return screen;
    }

    public int page() {
        return page;
    }

    public String search() {
        return search;
    }

    public UUID targetUuid() {
        return targetUuid;
    }

    public PunishmentType punishmentType() {
        return punishmentType;
    }

    public String reason() {
        return reason;
    }

    public void setInventory(Inventory inventory) {
        this.inventory = inventory;
    }

    @Override
    public @NotNull Inventory getInventory() {
        return inventory;
    }
}
