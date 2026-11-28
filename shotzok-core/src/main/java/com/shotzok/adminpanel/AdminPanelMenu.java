package com.shotzok.adminpanel;

import com.shotzok.core.ui.PlayerHeads;
import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.Statistic;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;

public final class AdminPanelMenu implements Listener {
    private final ShotzokAdminPanelPlugin plugin;

    public AdminPanelMenu(ShotzokAdminPanelPlugin plugin) {
        this.plugin = plugin;
    }

    public void openMain(Player player) {
        AdminPanelHolder holder = AdminPanelHolder.main();
        Inventory inventory = Bukkit.createInventory(holder, size("menus.main.size", 27), component(configString("menus.main.title", "&8Admin Panel")));
        holder.setInventory(inventory);
        fill(inventory, "menus.main.filler");
        Map<String, String> mainReplacements = Map.of(
                "verified_remaining", plugin.verifiedRemaining(player),
                "access_state", plugin.allowed(player) ? "&aAllowed" : "&cLocked"
        );
        setControl(inventory, "menus.main.player-search", mainReplacements);
        setControl(inventory, "menus.main.maintenance", Map.of("status", plugin.maintenanceEnabled() ? "&cON" : "&aOFF"));
        setControl(inventory, "menus.main.reload", mainReplacements);
        setControl(inventory, "menus.main.keyshop", mainReplacements);
        setControl(inventory, "menus.main.commands", mainReplacements);
        setControl(inventory, "menus.main.server-state", mainReplacements);
        setControl(inventory, "menus.main.free-keys", mainReplacements);
        setControl(inventory, "menus.main.spawn", mainReplacements);
        setControl(inventory, "menus.main.modpanel", mainReplacements);
        setControl(inventory, "menus.main.lock", mainReplacements);
        player.openInventory(inventory);
    }

    public void openPlayers(Player player, int page, String search) {
        List<OfflinePlayer> players = filteredPlayers(search);
        List<Integer> slots = slots("menus.players.player-slots", List.of(10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23, 24, 25, 28, 29, 30, 31, 32, 33, 34));
        int maxPage = players.isEmpty() ? 0 : Math.max(0, (players.size() - 1) / slots.size());
        int safePage = Math.max(0, Math.min(page, maxPage));
        AdminPanelHolder holder = AdminPanelHolder.players(safePage, search);
        Inventory inventory = Bukkit.createInventory(holder, size("menus.players.size", 54),
                component(replace(configString("menus.players.title", "&8Admin Players"), Map.of(
                        "page", String.valueOf(safePage + 1),
                        "max_page", String.valueOf(maxPage + 1),
                        "search", search == null || search.isBlank() ? "All" : search
                ))));
        holder.setInventory(inventory);
        fill(inventory, "menus.players.filler");
        int offset = safePage * slots.size();
        for (int index = 0; index < slots.size(); index++) {
            int playerIndex = offset + index;
            if (playerIndex >= players.size()) {
                break;
            }
            OfflinePlayer shown = players.get(playerIndex);
            inventory.setItem(slots.get(index), playerItem(shown));
            holder.bindPlayer(slots.get(index), shown.getUniqueId());
        }
        setControl(inventory, "menus.players.search", Map.of("search", search == null || search.isBlank() ? "All" : search));
        setControl(inventory, "menus.players.clear-search", Map.of());
        if (safePage > 0) {
            setControl(inventory, "menus.players.previous", Map.of("page", String.valueOf(safePage)));
        }
        if (safePage < maxPage) {
            setControl(inventory, "menus.players.next", Map.of("page", String.valueOf(safePage + 2)));
        }
        setControl(inventory, "menus.players.back", Map.of());
        setControl(inventory, "menus.players.refresh", Map.of());
        player.openInventory(inventory);
    }

    public void openPlayerActions(Player admin, UUID targetUuid) {
        OfflinePlayer target = Bukkit.getOfflinePlayer(targetUuid);
        String targetName = target.getName();
        if (targetName == null || targetName.isBlank()) {
            plugin.message(admin, "player-not-found", Map.of());
            openPlayers(admin, 0, plugin.search(admin));
            return;
        }
        boolean online = target.isOnline();
        AdminPanelHolder holder = AdminPanelHolder.playerActions(targetUuid);
        Inventory inventory = Bukkit.createInventory(holder, size("menus.actions.size", 27),
                component(replace(configString("menus.actions.title", "&8Admin %player%"), Map.of("player", targetName))));
        holder.setInventory(inventory);
        fill(inventory, "menus.actions.filler");
        inventory.setItem(configInt("menus.actions.target.slot", 4), playerItem(target));
        // Snapshot, profile, homes, teleport, and keyshop need the target online; hide them otherwise.
        if (online) {
            setControl(inventory, "menus.actions.snapshot", Map.of("player", targetName));
            setControl(inventory, "menus.actions.profile", Map.of("player", targetName));
            setControl(inventory, "menus.actions.homes", Map.of("player", targetName));
            setControl(inventory, "menus.actions.teleport", Map.of("player", targetName));
            setControl(inventory, "menus.actions.keyshop", Map.of("player", targetName));
        }
        setControl(inventory, "menus.actions.data", Map.of("player", targetName));
        setControl(inventory, "menus.actions.back", Map.of());
        admin.openInventory(inventory);
    }

    private void openReload(Player player) {
        AdminPanelHolder holder = AdminPanelHolder.reload();
        Inventory inventory = Bukkit.createInventory(holder, size("menus.reload.size", 27), component(configString("menus.reload.title", "&8Reload Configs")));
        holder.setInventory(inventory);
        fill(inventory, "menus.reload.filler");
        org.bukkit.configuration.ConfigurationSection section = plugin.getConfig().getConfigurationSection("menus.reload.buttons");
        if (section != null) {
            for (String key : section.getKeys(false)) {
                setControl(inventory, "menus.reload.buttons." + key, Map.of());
            }
        }
        setControl(inventory, "menus.reload.back", Map.of());
        player.openInventory(inventory);
    }

    private void openSimpleMenu(Player player, AdminPanelHolder holder, String rootPath, String titleFallback) {
        Inventory inventory = Bukkit.createInventory(holder, size(rootPath + ".size", 27), component(configString(rootPath + ".title", titleFallback)));
        holder.setInventory(inventory);
        fill(inventory, rootPath + ".filler");
        ConfigurationSection section = plugin.getConfig().getConfigurationSection(rootPath + ".buttons");
        if (section != null) {
            for (String key : section.getKeys(false)) {
                setControl(inventory, rootPath + ".buttons." + key, Map.of());
            }
        }
        setControl(inventory, rootPath + ".back", Map.of());
        player.openInventory(inventory);
    }

    private void openKeyshopActions(Player player, UUID targetUuid) {
        openSimpleMenu(player, AdminPanelHolder.keyshopActions(targetUuid), "menus.keyshop-actions", "&8Keyshop Actions");
    }

    private void openKeyshopItems(Player player, UUID targetUuid, String action) {
        // Keyshop admin commands only support online targets.
        Player target = Bukkit.getPlayer(targetUuid);
        if (target == null) {
            plugin.message(player, "player-offline", Map.of());
            openPlayers(player, 0, plugin.search(player));
            return;
        }
        AdminPanelHolder holder = AdminPanelHolder.keyshopItems(targetUuid, action);
        Inventory inventory = Bukkit.createInventory(holder, size("menus.keyshop-items.size", 54), component(replace(configString("menus.keyshop-items.title", "&8%action% Cosmetic"), Map.of("player", target.getName(), "action", action))));
        holder.setInventory(inventory);
        fill(inventory, "menus.keyshop-items.filler");
        List<Integer> slots = slots("menus.keyshop-items.item-slots", List.of(10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23, 24, 25, 28, 29, 30, 31, 32, 33, 34));
        List<String> itemIds = keyshopCosmeticIds();
        for (int index = 0; index < itemIds.size() && index < slots.size(); index++) {
            inventory.setItem(slots.get(index), item(
                    material("menus.keyshop-items.item.material", Material.NAME_TAG),
                    configString("menus.keyshop-items.item.name", "&e%item%"),
                    configStringList("menus.keyshop-items.item.lore"),
                    Map.of("player", target.getName(), "action", action, "item", itemIds.get(index))));
        }
        setControl(inventory, "menus.keyshop-items.back", Map.of());
        player.openInventory(inventory);
    }

    private void openLevelActions(Player player, UUID targetUuid) {
        OfflinePlayer target = Bukkit.getOfflinePlayer(targetUuid);
        String targetName = target.getName();
        if (targetName == null || targetName.isBlank()) {
            plugin.message(player, "player-not-found", Map.of());
            openPlayers(player, 0, plugin.search(player));
            return;
        }
        AdminPanelHolder holder = AdminPanelHolder.levelActions(targetUuid);
        Inventory inventory = Bukkit.createInventory(holder, size("menus.level-actions.size", 27), component(replace(configString("menus.level-actions.title", "&8Level %player%"), Map.of("player", targetName))));
        holder.setInventory(inventory);
        fill(inventory, "menus.level-actions.filler");
        ConfigurationSection section = plugin.getConfig().getConfigurationSection("menus.level-actions.buttons");
        if (section != null) {
            for (String key : section.getKeys(false)) {
                setControl(inventory, "menus.level-actions.buttons." + key, Map.of("player", targetName));
            }
        }
        setControl(inventory, "menus.level-actions.back", Map.of());
        player.openInventory(inventory);
    }

    private void openSafeCommands(Player player) {
        openSimpleMenu(player, AdminPanelHolder.safeCommands(), "menus.safe-commands", "&8Safe Commands");
    }

    private void openServerState(Player player) {
        AdminPanelHolder holder = AdminPanelHolder.serverState();
        Inventory inventory = Bukkit.createInventory(holder, size("menus.server-state.size", 27), component(configString("menus.server-state.title", "&8Server State")));
        holder.setInventory(inventory);
        fill(inventory, "menus.server-state.filler");
        Map<String, String> replacements = serverStateReplacements();
        setControl(inventory, "menus.server-state.status", replacements);
        setControl(inventory, "menus.server-state.performance", replacements);
        setControl(inventory, "menus.server-state.memory", replacements);
        setControl(inventory, "menus.server-state.worlds", replacements);
        setControl(inventory, "menus.server-state.refresh", replacements);
        setControl(inventory, "menus.server-state.back", replacements);
        player.openInventory(inventory);
    }

    private void openPlayerSnapshot(Player admin, UUID targetUuid) {
        Player target = Bukkit.getPlayer(targetUuid);
        if (target == null) {
            plugin.message(admin, "player-not-found", Map.of());
            openPlayers(admin, 0, plugin.search(admin));
            return;
        }
        AdminPanelHolder holder = AdminPanelHolder.playerSnapshot(targetUuid);
        Inventory inventory = Bukkit.createInventory(holder, size("menus.snapshot.size", 27),
                component(replace(configString("menus.snapshot.title", "&8Snapshot %player%"), Map.of("player", target.getName()))));
        holder.setInventory(inventory);
        fill(inventory, "menus.snapshot.filler");
        Map<String, String> replacements = playerSnapshotReplacements(target);
        inventory.setItem(configInt("menus.snapshot.head.slot", 4), playerItem(target));
        setControl(inventory, "menus.snapshot.location", replacements);
        setControl(inventory, "menus.snapshot.stats", replacements);
        setControl(inventory, "menus.snapshot.progression", replacements);
        setControl(inventory, "menus.snapshot.session", replacements);
        setControl(inventory, "menus.snapshot.refresh", replacements);
        setControl(inventory, "menus.snapshot.back", replacements);
        admin.openInventory(inventory);
    }

    private void openDataActions(Player player, UUID targetUuid) {
        OfflinePlayer target = Bukkit.getOfflinePlayer(targetUuid);
        String targetName = target.getName();
        if (targetName == null || targetName.isBlank()) {
            plugin.message(player, "player-not-found", Map.of());
            openPlayers(player, 0, plugin.search(player));
            return;
        }
        AdminPanelHolder holder = AdminPanelHolder.dataActions(targetUuid);
        Inventory inventory = Bukkit.createInventory(holder, size("menus.data-actions.size", 27),
                component(replace(configString("menus.data-actions.title", "&8Data %player%"), Map.of("player", targetName))));
        holder.setInventory(inventory);
        fill(inventory, "menus.data-actions.filler");
        ConfigurationSection section = plugin.getConfig().getConfigurationSection("menus.data-actions.buttons");
        if (section != null) {
            for (String key : section.getKeys(false)) {
                String path = "menus.data-actions.buttons." + key;
                if (!ShotzokAdminPanelPlugin.mayResetScope(player, configString(path + ".scope", key))) {
                    // Unknown scopes (a retired feature) and wipe scopes the viewer
                    // lacks permission for are not offered at all.
                    continue;
                }
                setControl(inventory, path, Map.of("player", targetName));
            }
        }
        setControl(inventory, "menus.data-actions.back", Map.of());
        player.openInventory(inventory);
    }

    private void openConfirm(Player player, UUID targetUuid, String action, String command) {
        AdminPanelHolder holder = AdminPanelHolder.confirmAction(targetUuid, action, command);
        Inventory inventory = Bukkit.createInventory(holder, size("menus.confirm-action.size", 27), component(configString("menus.confirm-action.title", "&8Confirm Action")));
        holder.setInventory(inventory);
        fill(inventory, "menus.confirm-action.filler");
        inventory.setItem(configInt("menus.confirm-action.info.slot", 13), item(
                material("menus.confirm-action.info.material", Material.PAPER),
                configString("menus.confirm-action.info.name", "&e%action%"),
                configStringList("menus.confirm-action.info.lore"),
                Map.of("action", action, "command", command)));
        setControl(inventory, "menus.confirm-action.confirm", Map.of("action", action, "command", command));
        setControl(inventory, "menus.confirm-action.cancel", Map.of("action", action, "command", command));
        player.openInventory(inventory);
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (!(event.getView().getTopInventory().getHolder() instanceof AdminPanelHolder holder)) {
            return;
        }
        event.setCancelled(true);
        if (!plugin.canUsePanel(player)) {
            player.closeInventory();
            plugin.message(player, "not-allowed", Map.of());
            return;
        }
        int slot = event.getRawSlot();
        if (slot < 0 || slot >= event.getView().getTopInventory().getSize()) {
            return;
        }
        switch (holder.screen()) {
            case MAIN -> handleMainClick(player, slot);
            case PLAYERS -> handlePlayersClick(player, holder, slot);
            case PLAYER_ACTIONS -> handleActionsClick(player, holder, slot);
            case RELOAD -> handleReloadClick(player, slot);
            case KEYSHOP_ACTIONS -> handleConfiguredActionClick(player, holder, slot, "menus.keyshop-actions", (key, configured) -> openKeyshopItems(player, holder.targetUuid(), configString(configured + ".action", key)));
            case KEYSHOP_ITEMS -> handleKeyshopItemClick(player, holder, slot);
            case LEVEL_ACTIONS -> handleLevelActionClick(player, holder, slot);
            case SAFE_COMMANDS -> handleSafeCommandClick(player, slot);
            case SERVER_STATE -> handleServerStateClick(player, slot);
            case PLAYER_SNAPSHOT -> handlePlayerSnapshotClick(player, holder, slot);
            case DATA_ACTIONS -> handleDataActionClick(player, holder, slot);
            case CONFIRM_ACTION -> handleConfirmActionClick(player, holder, slot);
        }
    }

    private void handleMainClick(Player player, int slot) {
        if (slot == configInt("menus.main.player-search.slot", 10)) {
            click(player);
            openPlayers(player, 0, plugin.search(player));
            return;
        }
        if (slot == configInt("menus.main.maintenance.slot", 11)) {
            click(player);
            if (plugin.maintenanceEnabled()) {
                plugin.runCommand(player, "maintenance off", "maintenance-off");
                openMain(player);
            } else {
                openConfirm(player, null, "Enable Maintenance", "maintenance on");
            }
            return;
        }
        if (slot == configInt("menus.main.reload.slot", 12)) {
            click(player);
            openReload(player);
            return;
        }
        if (slot == configInt("menus.main.keyshop.slot", 13)) {
            click(player);
            plugin.message(player, "helper-keyshop", Map.of());
            return;
        }
        if (slot == configInt("menus.main.commands.slot", 17)) {
            click(player);
            openSafeCommands(player);
            return;
        }
        if (slot == configInt("menus.main.server-state.slot", 18)) {
            click(player);
            openServerState(player);
            return;
        }
        if (slot == configInt("menus.main.free-keys.slot", 19)) {
            click(player);
            plugin.openFreeKeys(player);
            return;
        }
        if (slot == configInt("menus.main.spawn.slot", 15)) {
            click(player);
            openConfirm(player, null, "Set Spawn", "spawn set");
            return;
        }
        if (slot == configInt("menus.main.modpanel.slot", 16)) {
            click(player);
            plugin.runCommand(player, "modpanel");
            return;
        }
        if (slot == configInt("menus.main.lock.slot", 22)) {
            click(player);
            plugin.runCommand(player, "adminpanel lock");
            player.closeInventory();
        }
    }

    private void handlePlayersClick(Player player, AdminPanelHolder holder, int slot) {
        if (slot == configInt("menus.players.search.slot", 45)) {
            click(player);
            plugin.beginSearch(player);
            return;
        }
        if (slot == configInt("menus.players.clear-search.slot", 46)) {
            click(player);
            plugin.setSearch(player, "");
            openPlayers(player, 0, "");
            return;
        }
        if (slot == configInt("menus.players.previous.slot", 48) && holder.page() > 0) {
            click(player);
            openPlayers(player, holder.page() - 1, holder.search());
            return;
        }
        if (slot == configInt("menus.players.back.slot", 49)) {
            click(player);
            openMain(player);
            return;
        }
        if (slot == configInt("menus.players.next.slot", 50)) {
            click(player);
            openPlayers(player, holder.page() + 1, holder.search());
            return;
        }
        if (slot == configInt("menus.players.refresh.slot", 53)) {
            click(player);
            openPlayers(player, holder.page(), holder.search());
            return;
        }
        UUID clicked = holder.playerAt(slot);
        if (clicked == null) {
            return;
        }
        click(player);
        openPlayerActions(player, clicked);
    }

    private void handleActionsClick(Player admin, AdminPanelHolder holder, int slot) {
        UUID targetUuid = holder.targetUuid();
        OfflinePlayer target = Bukkit.getOfflinePlayer(targetUuid);
        String targetName = target.getName();
        if (targetName == null || targetName.isBlank()) {
            plugin.message(admin, "player-not-found", Map.of());
            openPlayers(admin, 0, plugin.search(admin));
            return;
        }
        boolean online = target.isOnline();
        if (slot == configInt("menus.actions.back.slot", 26)) {
            click(admin);
            openPlayers(admin, 0, plugin.search(admin));
            return;
        }
        if (slot == configInt("menus.actions.profile.slot", 10)) {
            if (requireOnline(admin, online)) {
                click(admin);
                plugin.runCommand(admin, "profile " + targetName);
            }
            return;
        }
        if (slot == configInt("menus.actions.snapshot.slot", 13)) {
            if (requireOnline(admin, online)) {
                click(admin);
                openPlayerSnapshot(admin, targetUuid);
            }
            return;
        }
        if (slot == configInt("menus.actions.homes.slot", 11)) {
            if (requireOnline(admin, online)) {
                click(admin);
                plugin.runCommand(admin, "home admin " + targetName);
            }
            return;
        }
        if (slot == configInt("menus.actions.teleport.slot", 12)) {
            if (requireOnline(admin, online)) {
                click(admin);
                openConfirm(admin, targetUuid, "Teleport to " + targetName, "__teleport__");
            }
            return;
        }
        if (slot == configInt("menus.actions.keyshop.slot", 14)) {
            if (requireOnline(admin, online)) {
                click(admin);
                openKeyshopActions(admin, targetUuid);
            }
            return;
        }
        if (slot == configInt("menus.actions.data.slot", 17)) {
            click(admin);
            openDataActions(admin, targetUuid);
        }
    }

    private boolean requireOnline(Player admin, boolean online) {
        if (online) {
            return true;
        }
        plugin.message(admin, "player-offline", Map.of());
        return false;
    }

    private void handleReloadClick(Player player, int slot) {
        org.bukkit.configuration.ConfigurationSection section = plugin.getConfig().getConfigurationSection("menus.reload.buttons");
        if (section != null) {
            for (String key : section.getKeys(false)) {
                String path = "menus.reload.buttons." + key;
                if (slot == configInt(path + ".slot", -1)) {
                    click(player);
                    plugin.runCommand(player, configString(path + ".command", ""), "reload-config");
                    return;
                }
            }
        }
        if (slot == configInt("menus.reload.back.slot", 26)) {
            click(player);
            openMain(player);
        }
    }

    private void handleConfirmActionClick(Player player, AdminPanelHolder holder, int slot) {
        if (slot == configInt("menus.confirm-action.confirm.slot", 11)) {
            plugin.play(player, "sounds.confirm");
            if (holder.command().startsWith("__data__:")) {
                handleConfirmedDataAction(player, holder);
                return;
            }
            if (holder.command().equals("__teleport__")) {
                Player target = Bukkit.getPlayer(holder.targetUuid());
                if (target == null) {
                    plugin.message(player, "player-not-found", Map.of());
                    openPlayers(player, 0, plugin.search(player));
                    return;
                }
                player.teleport(target.getLocation());
                plugin.logAudit(player, "teleport", target.getName());
            } else {
                plugin.runCommand(player, holder.command(), "confirm-action");
            }
            openMain(player);
            return;
        }
        if (slot == configInt("menus.confirm-action.cancel.slot", 15)) {
            click(player);
            openMain(player);
        }
    }

    private void handleConfirmedDataAction(Player player, AdminPanelHolder holder) {
        OfflinePlayer target = Bukkit.getOfflinePlayer(holder.targetUuid());
        String targetName = target.getName();
        if (targetName == null || targetName.isBlank()) {
            plugin.message(player, "player-not-found", Map.of());
            openPlayers(player, 0, plugin.search(player));
            return;
        }
        String command = holder.command();
        if (!command.endsWith(":final")) {
            openConfirm(player, holder.targetUuid(), "FINAL " + holder.action(), command + ":final");
            return;
        }
        String scope = command.substring("__data__:".length(), command.length() - ":final".length());
        plugin.resetPlayerData(player, target, scope);
        openPlayerActions(player, holder.targetUuid());
    }

    private void handleKeyshopItemClick(Player player, AdminPanelHolder holder, int slot) {
        // Keyshop admin commands only support online targets.
        Player target = Bukkit.getPlayer(holder.targetUuid());
        if (target == null) {
            plugin.message(player, "player-offline", Map.of());
            openPlayerActions(player, holder.targetUuid());
            return;
        }
        List<Integer> slots = slots("menus.keyshop-items.item-slots", List.of(10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23, 24, 25, 28, 29, 30, 31, 32, 33, 34));
        int index = slots.indexOf(slot);
        List<String> itemIds = keyshopCosmeticIds();
        if (index >= 0 && index < itemIds.size()) {
            click(player);
            plugin.runCommand(player, "keyshop admin " + holder.action() + " " + target.getName() + " " + itemIds.get(index), "keyshop-admin");
            openPlayerActions(player, target.getUniqueId());
            return;
        }
        if (slot == configInt("menus.keyshop-items.back.slot", 49)) {
            click(player);
            openKeyshopActions(player, holder.targetUuid());
        }
    }

    private void handleLevelActionClick(Player player, AdminPanelHolder holder, int slot) {
        OfflinePlayer target = Bukkit.getOfflinePlayer(holder.targetUuid());
        String targetName = target.getName();
        if (targetName == null || targetName.isBlank()) {
            plugin.message(player, "player-not-found", Map.of());
            openPlayers(player, 0, plugin.search(player));
            return;
        }
        ConfigurationSection section = plugin.getConfig().getConfigurationSection("menus.level-actions.buttons");
        if (section != null) {
            for (String key : section.getKeys(false)) {
                String path = "menus.level-actions.buttons." + key;
                if (slot == configInt(path + ".slot", -1)) {
                    click(player);
                    plugin.runCommand(player, replace(configString(path + ".command", ""), Map.of("player", targetName)), "level-admin");
                    openPlayerActions(player, holder.targetUuid());
                    return;
                }
            }
        }
        if (slot == configInt("menus.level-actions.back.slot", 26)) {
            click(player);
            openPlayerActions(player, holder.targetUuid());
        }
    }

    private void handleSafeCommandClick(Player player, int slot) {
        ConfigurationSection section = plugin.getConfig().getConfigurationSection("menus.safe-commands.buttons");
        if (section != null) {
            for (String key : section.getKeys(false)) {
                String path = "menus.safe-commands.buttons." + key;
                if (slot == configInt(path + ".slot", -1)) {
                    click(player);
                    plugin.runCommand(player, configString(path + ".command", ""), "safe-command");
                    return;
                }
            }
        }
        if (slot == configInt("menus.safe-commands.back.slot", 26)) {
            click(player);
            openMain(player);
        }
    }

    private void handleServerStateClick(Player player, int slot) {
        if (slot == configInt("menus.server-state.refresh.slot", 25)) {
            click(player);
            openServerState(player);
            return;
        }
        if (slot == configInt("menus.server-state.back.slot", 26)) {
            click(player);
            openMain(player);
        }
    }

    private void handlePlayerSnapshotClick(Player player, AdminPanelHolder holder, int slot) {
        if (slot == configInt("menus.snapshot.refresh.slot", 25)) {
            click(player);
            openPlayerSnapshot(player, holder.targetUuid());
            return;
        }
        if (slot == configInt("menus.snapshot.back.slot", 26)) {
            click(player);
            openPlayerActions(player, holder.targetUuid());
        }
    }

    /**
     * The Data menu is offered for offline players too, and every scope except
     * {@code full} resets UUID-keyed files and module stores that do not need
     * the player online. Only {@code full}, which also clears the live
     * inventory, XP, statistics, advancements and Keys, requires them online.
     */
    private void handleDataActionClick(Player player, AdminPanelHolder holder, int slot) {
        OfflinePlayer target = Bukkit.getOfflinePlayer(holder.targetUuid());
        String targetName = target.getName();
        if (targetName == null || targetName.isBlank()) {
            plugin.message(player, "player-not-found", Map.of());
            openPlayers(player, 0, plugin.search(player));
            return;
        }
        ConfigurationSection section = plugin.getConfig().getConfigurationSection("menus.data-actions.buttons");
        if (section != null) {
            for (String key : section.getKeys(false)) {
                String path = "menus.data-actions.buttons." + key;
                String scope = configString(path + ".scope", key);
                if (slot == configInt(path + ".slot", -1)
                        && ShotzokAdminPanelPlugin.mayResetScope(player, scope)) {
                    if (ShotzokAdminPanelPlugin.requiresOnlineTarget(scope) && !target.isOnline()) {
                        plugin.play(player, "sounds.failed");
                        plugin.message(player, "player-offline", Map.of());
                        return;
                    }
                    click(player);
                    String label = configString(path + ".label", scope);
                    openConfirm(player, target.getUniqueId(), "Reset " + label + " for " + targetName, "__data__:" + scope);
                    return;
                }
            }
        }
        if (slot == configInt("menus.data-actions.back.slot", 26)) {
            click(player);
            openPlayerActions(player, holder.targetUuid());
        }
    }

    private void handleConfiguredActionClick(Player player, AdminPanelHolder holder, int slot, String rootPath, ActionClick actionClick) {
        ConfigurationSection section = plugin.getConfig().getConfigurationSection(rootPath + ".buttons");
        if (section != null) {
            for (String key : section.getKeys(false)) {
                String path = rootPath + ".buttons." + key;
                if (slot == configInt(path + ".slot", -1)) {
                    click(player);
                    actionClick.accept(key, path);
                    return;
                }
            }
        }
        if (slot == configInt(rootPath + ".back.slot", 26)) {
            click(player);
            openPlayerActions(player, holder.targetUuid());
        }
    }

    private static final int MAX_OFFLINE_RESULTS = 81;

    private List<OfflinePlayer> filteredPlayers(String search) {
        String needle = search == null ? "" : search.toLowerCase(java.util.Locale.ROOT).trim();
        List<OfflinePlayer> players = new ArrayList<>();
        java.util.Set<UUID> seen = new java.util.HashSet<>();
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (needle.isBlank() || online.getName().toLowerCase(java.util.Locale.ROOT).contains(needle)) {
                players.add(online);
                seen.add(online.getUniqueId());
            }
        }
        // Offline players are only searched with a non-blank query so browsing
        // without a search does not list the server's entire player history.
        if (!needle.isBlank()) {
            int added = 0;
            for (OfflinePlayer offline : Bukkit.getOfflinePlayers()) {
                if (added >= MAX_OFFLINE_RESULTS) {
                    break;
                }
                String name = offline.getName();
                if (name == null || seen.contains(offline.getUniqueId()) || !name.toLowerCase(java.util.Locale.ROOT).contains(needle)) {
                    continue;
                }
                players.add(offline);
                seen.add(offline.getUniqueId());
                added++;
            }
        }
        players.sort(Comparator.comparing(player -> player.getName() == null ? "" : player.getName(), String.CASE_INSENSITIVE_ORDER));
        return players;
    }

    private String displayName(OfflinePlayer player) {
        String name = player.getName();
        return name == null || name.isBlank() ? player.getUniqueId().toString().substring(0, 8) : name;
    }

    private ItemStack playerItem(OfflinePlayer player) {
        ItemStack stack = new ItemStack(Material.PLAYER_HEAD);
        ItemMeta meta = stack.getItemMeta();
        if (meta instanceof SkullMeta skullMeta) {
            PlayerHeads.applyCachedSkin(skullMeta, player);
        }
        Map<String, String> replacements = playerReplacements(player);
        meta.displayName(component(replace(configString("menus.players.player-item.name", "&e%player%"), replacements)));
        meta.lore(configStringList("menus.players.player-item.lore").stream()
                .map(line -> replace(line, replacements))
                .filter(line -> !line.isBlank())
                .map(this::component)
                .toList());
        stack.setItemMeta(meta);
        return stack;
    }

    private Map<String, String> serverStateReplacements() {
        Runtime runtime = Runtime.getRuntime();
        long max = runtime.maxMemory() / 1024L / 1024L;
        long total = runtime.totalMemory() / 1024L / 1024L;
        long free = runtime.freeMemory() / 1024L / 1024L;
        long used = Math.max(0L, total - free);
        List<String> worldNames = Bukkit.getWorlds().stream().map(World::getName).sorted(String.CASE_INSENSITIVE_ORDER).toList();
        Map<String, String> replacements = new HashMap<>();
        replacements.put("online", String.valueOf(Bukkit.getOnlinePlayers().size()));
        replacements.put("max_players", String.valueOf(Bukkit.getMaxPlayers()));
        replacements.put("maintenance", plugin.maintenanceEnabled() ? "&cON" : "&aOFF");
        replacements.put("uptime", plugin.uptime());
        replacements.put("tps", tps());
        replacements.put("mspt", averageTickTime());
        replacements.put("memory_used", String.valueOf(used));
        replacements.put("memory_total", String.valueOf(total));
        replacements.put("memory_max", String.valueOf(max));
        replacements.put("world_count", String.valueOf(worldNames.size()));
        replacements.put("worlds", String.join(", ", worldNames));
        return replacements;
    }

    private Map<String, String> playerSnapshotReplacements(Player player) {
        Map<String, String> replacements = new HashMap<>(playerReplacements(player));
        replacements.put("uuid", player.getUniqueId().toString());
        replacements.put("gamemode", player.getGameMode().name());
        replacements.put("health", String.format(java.util.Locale.ROOT, "%.1f", player.getHealth()));
        replacements.put("food", String.valueOf(player.getFoodLevel()));
        replacements.put("ping", String.valueOf(player.getPing()));
        replacements.put("playtime", formatSeconds(Math.max(0L, player.getStatistic(Statistic.PLAY_ONE_MINUTE) / 20L)));
        replacements.put("keys", keys(player));
        File file = new File(new File(new File(plugin.bukkitPlugin().getDataFolder(), "data"), "advancement-xp"), "players/" + player.getUniqueId() + ".yml");
        if (file.isFile()) {
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
            replacements.put("level", String.valueOf(yaml.getInt("level", 1)));
            replacements.put("xp", String.valueOf(yaml.getLong("xp", 0L)));
        } else {
            replacements.put("level", "n/a");
            replacements.put("xp", "n/a");
        }
        return replacements;
    }

    private Map<String, String> playerReplacements(OfflinePlayer player) {
        Player online = player.getPlayer();
        return Map.of(
                "player", displayName(player),
                "world", online == null ? "Offline" : online.getWorld().getName(),
                "x", online == null ? "-" : String.valueOf(online.getLocation().getBlockX()),
                "y", online == null ? "-" : String.valueOf(online.getLocation().getBlockY()),
                "z", online == null ? "-" : String.valueOf(online.getLocation().getBlockZ())
        );
    }

    private String tps() {
        try {
            double[] values = (double[]) Bukkit.getServer().getClass().getMethod("getTPS").invoke(Bukkit.getServer());
            return String.format(java.util.Locale.ROOT, "%.2f", Math.min(20D, values[0]));
        } catch (ReflectiveOperationException | ClassCastException exception) {
            return "n/a";
        }
    }

    private String averageTickTime() {
        try {
            Object value = Bukkit.getServer().getClass().getMethod("getAverageTickTime").invoke(Bukkit.getServer());
            if (value instanceof Number number) {
                return String.format(java.util.Locale.ROOT, "%.2f", number.doubleValue());
            }
        } catch (ReflectiveOperationException exception) {
            return "n/a";
        }
        return "n/a";
    }

    private String keys(Player player) {
        String placeholder = configString("menus.snapshot.keys-placeholder", "");
        if (placeholder.isBlank() || !Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            return "n/a";
        }
        try {
            Class<?> papi = Class.forName("me.clip.placeholderapi.PlaceholderAPI");
            Object value = papi.getMethod("setPlaceholders", org.bukkit.OfflinePlayer.class, String.class).invoke(null, player, placeholder);
            String output = String.valueOf(value);
            return output.contains("%") ? "n/a" : output;
        } catch (ReflectiveOperationException exception) {
            return "n/a";
        }
    }

    private String formatSeconds(long seconds) {
        long days = seconds / 86400L;
        long hours = (seconds % 86400L) / 3600L;
        long minutes = (seconds % 3600L) / 60L;
        if (days > 0L) {
            return days + "d " + hours + "h";
        }
        if (hours > 0L) {
            return hours + "h " + minutes + "m";
        }
        return minutes + "m";
    }

    private List<String> keyshopCosmeticIds() {
        File file = new File(plugin.bukkitPlugin().getDataFolder(), "keyshop.yml");
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        List<String> ids = new ArrayList<>();
        ConfigurationSection colors = yaml.getConfigurationSection("colors");
        if (colors != null) {
            ids.addAll(colors.getKeys(false));
        }
        ConfigurationSection suffixes = yaml.getConfigurationSection("suffixes");
        if (suffixes != null) {
            ids.addAll(suffixes.getKeys(false));
        }
        ids.sort(String.CASE_INSENSITIVE_ORDER);
        return ids;
    }

    private void setControl(Inventory inventory, String path, Map<String, String> replacements) {
        if (!plugin.getConfig().getBoolean(path + ".enabled", true)) {
            return;
        }
        inventory.setItem(configInt(path + ".slot", 0), item(
                material(path + ".material", Material.STONE),
                configString(path + ".name", "&fButton"),
                configStringList(path + ".lore"),
                replacements
        ));
    }

    private ItemStack item(Material material, String name, List<String> lore, Map<String, String> replacements) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(component(replace(name, replacements)));
        meta.lore(lore.stream()
                .map(line -> replace(line, replacements))
                .filter(line -> !line.isBlank())
                .map(this::component)
                .toList());
        stack.setItemMeta(meta);
        return stack;
    }

    private void fill(Inventory inventory, String path) {
        if (!plugin.getConfig().getBoolean(path + ".enabled", true)) {
            return;
        }
        ItemStack filler = item(material(path + ".material", Material.GRAY_STAINED_GLASS_PANE), configString(path + ".name", " "), List.of(), Map.of());
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            inventory.setItem(slot, filler);
        }
    }

    private void click(Player player) {
        plugin.play(player, "sounds.click");
    }

    private List<Integer> slots(String path, List<Integer> fallback) {
        List<Integer> configured = plugin.getConfig().getIntegerList(path);
        return configured.isEmpty() ? fallback : configured;
    }

    private int size(String path, int fallback) {
        int size = plugin.getConfig().getInt(path, fallback);
        return Math.max(9, Math.min(54, ((size + 8) / 9) * 9));
    }

    private int configInt(String path, int fallback) {
        return plugin.getConfig().getInt(path, fallback);
    }

    private String configString(String path, String fallback) {
        return plugin.getConfig().getString(path, fallback);
    }

    private List<String> configStringList(String path) {
        return plugin.getConfig().getStringList(path);
    }

    private Material material(String path, Material fallback) {
        Material material = Material.matchMaterial(plugin.getConfig().getString(path, fallback.name()));
        return material == null ? fallback : material;
    }

    private String replace(String input, Map<String, String> replacements) {
        return plugin.replace(input, replacements);
    }

    private net.kyori.adventure.text.Component component(String input) {
        return plugin.component(input);
    }

    @FunctionalInterface
    private interface ActionClick {
        void accept(String key, String configuredPath);
    }
}
