package com.shotzok.adminpanel;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.jetbrains.annotations.NotNull;

public final class AdminPanelHolder implements InventoryHolder {
    public enum Screen {
        MAIN,
        PLAYERS,
        PLAYER_ACTIONS,
        RELOAD,
        KEYSHOP_ACTIONS,
        KEYSHOP_ITEMS,
        LEVEL_ACTIONS,
        SAFE_COMMANDS,
        SERVER_STATE,
        PLAYER_SNAPSHOT,
        DATA_ACTIONS,
        CONFIRM_ACTION
    }

    private final Screen screen;
    private final int page;
    private final String search;
    private final UUID targetUuid;
    private final String action;
    private final String command;
    private final Map<Integer, UUID> playerSlots = new HashMap<>();
    private Inventory inventory;

    private AdminPanelHolder(Screen screen, int page, String search, UUID targetUuid) {
        this(screen, page, search, targetUuid, "", "");
    }

    private AdminPanelHolder(Screen screen, int page, String search, UUID targetUuid, String action, String command) {
        this.screen = screen;
        this.page = page;
        this.search = search == null ? "" : search;
        this.targetUuid = targetUuid;
        this.action = action == null ? "" : action;
        this.command = command == null ? "" : command;
    }

    public static AdminPanelHolder main() {
        return new AdminPanelHolder(Screen.MAIN, 0, "", null);
    }

    public static AdminPanelHolder players(int page, String search) {
        return new AdminPanelHolder(Screen.PLAYERS, page, search, null);
    }

    public static AdminPanelHolder playerActions(UUID targetUuid) {
        return new AdminPanelHolder(Screen.PLAYER_ACTIONS, 0, "", targetUuid);
    }

    public static AdminPanelHolder reload() {
        return new AdminPanelHolder(Screen.RELOAD, 0, "", null);
    }

    public static AdminPanelHolder keyshopActions(UUID targetUuid) {
        return new AdminPanelHolder(Screen.KEYSHOP_ACTIONS, 0, "", targetUuid);
    }

    public static AdminPanelHolder keyshopItems(UUID targetUuid, String action) {
        return new AdminPanelHolder(Screen.KEYSHOP_ITEMS, 0, "", targetUuid, action, "");
    }

    public static AdminPanelHolder levelActions(UUID targetUuid) {
        return new AdminPanelHolder(Screen.LEVEL_ACTIONS, 0, "", targetUuid);
    }

    public static AdminPanelHolder safeCommands() {
        return new AdminPanelHolder(Screen.SAFE_COMMANDS, 0, "", null);
    }

    public static AdminPanelHolder serverState() {
        return new AdminPanelHolder(Screen.SERVER_STATE, 0, "", null);
    }

    public static AdminPanelHolder playerSnapshot(UUID targetUuid) {
        return new AdminPanelHolder(Screen.PLAYER_SNAPSHOT, 0, "", targetUuid);
    }

    public static AdminPanelHolder dataActions(UUID targetUuid) {
        return new AdminPanelHolder(Screen.DATA_ACTIONS, 0, "", targetUuid);
    }

    public static AdminPanelHolder confirmAction(UUID targetUuid, String action, String command) {
        return new AdminPanelHolder(Screen.CONFIRM_ACTION, 0, "", targetUuid, action, command);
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

    public String action() {
        return action;
    }

    public String command() {
        return command;
    }

    /**
     * Binds a rendered player head to the player it shows. A click resolves
     * the head through this binding rather than by re-running the search and
     * indexing into it, which a join or quit in between would shift onto a
     * different player.
     */
    public void bindPlayer(int slot, UUID playerUuid) {
        playerSlots.put(slot, playerUuid);
    }

    /** The player whose head was rendered in this slot, or {@code null}. */
    public UUID playerAt(int slot) {
        return playerSlots.get(slot);
    }

    public void setInventory(Inventory inventory) {
        this.inventory = inventory;
    }

    @Override
    public @NotNull Inventory getInventory() {
        return inventory;
    }
}
