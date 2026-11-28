package com.shotzok.homes;

import com.shotzok.core.text.ConfigText;
import com.shotzok.core.text.ConfiguredLore;
import java.util.List;
import java.util.Map;
import java.util.Comparator;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

public final class HomesChestMenu implements Listener {
    private static final LegacyComponentSerializer LEGACY_SECTION =
            LegacyComponentSerializer.legacySection();

    private final ShotzokHomesPlugin plugin;
    private final HomesService homesService;

    public HomesChestMenu(ShotzokHomesPlugin plugin, HomesService homesService) {
        this.plugin = plugin;
        this.homesService = homesService;
    }

    public void openList(Player player) {
        HomeMenuHolder holder = new HomeMenuHolder(HomeMenuHolder.Type.LIST, 0);
        Inventory inventory = Bukkit.createInventory(holder, size(), legacy(plugin.getConfig().getString("fallback-gui.title", "&6Homes")));
        holder.setInventory(inventory);
        fill(inventory);

        List<Integer> slots = homeSlots();
        int limit = plugin.homeLimit(player);
        int displayLimit = plugin.displayHomeLimit(player);
        Map<Integer, HomeData> homes = homesService.homes(player.getUniqueId());
        for (int index = 0; index < displayLimit && index < slots.size(); index++) {
            int homeSlot = index + 1;
            HomeData home = homes.get(homeSlot);
            if (!HomeSlotPolicy.isUnlocked(homeSlot, limit, home != null)) {
                inventory.setItem(slots.get(index), item(
                        material("locked-homes.item.material", Material.RED_STAINED_GLASS_PANE),
                        plugin.getConfig().getString("locked-homes.item.name", "&cLOCKED"),
                        plugin.getConfig().getStringList("locked-homes.item.lore")));
                continue;
            }
            inventory.setItem(slots.get(index), home == null
                    ? item(material("fallback-gui.new-home-material", Material.LIME_BED), plugin.getConfig().getString("dialog.empty-home-label", "New Home"), List.of())
                    : item(material("fallback-gui.home-material", Material.WHITE_BED),
                    ConfigText.legacySection("%home%", Map.of("home", home.name())),
                    List.of()));
        }
        player.openInventory(inventory);
    }

    public void openDetail(Player player, int slot) {
        HomeData home = homesService.home(player.getUniqueId(), slot).orElse(null);
        if (home == null) {
            plugin.message(player, "home-missing");
            openList(player);
            return;
        }

        HomeMenuHolder holder = new HomeMenuHolder(HomeMenuHolder.Type.DETAIL, slot);
        Inventory inventory = Bukkit.createInventory(holder, size(), legacy(replace(plugin.getConfig().getString("fallback-gui.home-title", "&6%home%"), home)));
        holder.setInventory(inventory);
        fill(inventory);
        inventory.setItem(plugin.getConfig().getInt("fallback-gui.detail.teleport-slot", 10), item(material("fallback-gui.teleport-material", Material.ENDER_PEARL), plugin.getConfig().getString("dialog.buttons.teleport", "Teleport"), List.of()));
        inventory.setItem(plugin.getConfig().getInt("fallback-gui.detail.rename-slot", 12), item(material("fallback-gui.rename-material", Material.NAME_TAG), plugin.getConfig().getString("dialog.buttons.rename", "Rename"), plugin.getConfig().getStringList("fallback-gui.rename-lore").stream().map(line -> line.replace("%slot%", String.valueOf(slot))).toList()));
        inventory.setItem(plugin.getConfig().getInt("fallback-gui.detail.delete-slot", 14), item(material("fallback-gui.delete-material", Material.BARRIER), plugin.getConfig().getString("dialog.buttons.delete", "&cDelete"), List.of()));
        inventory.setItem(plugin.getConfig().getInt("fallback-gui.detail.back-slot", 22), item(material("fallback-gui.back-material", Material.ARROW), plugin.getConfig().getString("dialog.buttons.back", "Back"), List.of()));
        player.openInventory(inventory);
    }

    public void openAdminList(Player admin, UUID targetUuid, String targetName) {
        List<HomeData> homes = homesService.homes(targetUuid).values().stream()
                .sorted(Comparator.comparingInt(HomeData::slot))
                .toList();
        if (homes.isEmpty()) {
            plugin.message(admin, "admin-no-homes", Map.of("player", targetName));
            return;
        }

        HomeMenuHolder holder = new HomeMenuHolder(HomeMenuHolder.Type.ADMIN_LIST, 0, targetUuid, targetName);
        Inventory inventory = Bukkit.createInventory(holder, size(), legacy(
                ConfigText.legacySection(
                        plugin.getConfig().getString(
                                "dialog.admin-title", "&6%player%'s Homes"),
                        Map.of("player", targetName))));
        holder.setInventory(inventory);
        fill(inventory);

        List<Integer> slots = homeSlots();
        for (int index = 0; index < homes.size() && index < slots.size(); index++) {
            HomeData home = homes.get(index);
            inventory.setItem(slots.get(index), item(
                    material("fallback-gui.home-material", Material.WHITE_BED),
                    ConfigText.legacySection(
                            "%home%", Map.of("home", home.name())),
                    List.of("&7Click to teleport.")));
        }
        admin.openInventory(inventory);
    }

    private void openDeleteConfirm(Player player, int slot) {
        HomeData home = homesService.home(player.getUniqueId(), slot).orElse(null);
        if (home == null) {
            plugin.message(player, "home-missing");
            openList(player);
            return;
        }

        HomeMenuHolder holder = new HomeMenuHolder(HomeMenuHolder.Type.DELETE_CONFIRM, slot);
        Inventory inventory = Bukkit.createInventory(holder, size(), legacy(replace(plugin.getConfig().getString("fallback-gui.delete-title", "&cDelete %home%"), home)));
        holder.setInventory(inventory);
        fill(inventory);
        inventory.setItem(plugin.getConfig().getInt("fallback-gui.delete.confirm-slot", 11), item(material("fallback-gui.delete-material", Material.BARRIER), plugin.getConfig().getString("dialog.buttons.confirm-delete", "&cDelete"), List.of()));
        inventory.setItem(plugin.getConfig().getInt("fallback-gui.delete.cancel-slot", 15), item(material("fallback-gui.back-material", Material.ARROW), plugin.getConfig().getString("dialog.buttons.cancel", "Cancel"), List.of()));
        player.openInventory(inventory);
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (!(event.getView().getTopInventory().getHolder() instanceof HomeMenuHolder holder)) {
            return;
        }
        event.setCancelled(true);
        int rawSlot = event.getRawSlot();
        if (rawSlot < 0 || rawSlot >= event.getView().getTopInventory().getSize()) {
            return;
        }

        switch (holder.type()) {
            case LIST -> handleListClick(player, rawSlot);
            case DETAIL -> handleDetailClick(player, holder.slot(), rawSlot);
            case DELETE_CONFIRM -> handleDeleteConfirmClick(player, holder.slot(), rawSlot);
            case ADMIN_LIST -> handleAdminListClick(player, holder, rawSlot);
        }
    }

    private void handleListClick(Player player, int rawSlot) {
        List<Integer> slots = homeSlots();
        int index = slots.indexOf(rawSlot);
        if (index < 0) {
            return;
        }
        int homeSlot = index + 1;
        boolean hasStoredHome = homesService.home(player.getUniqueId(), homeSlot).isPresent();
        if (!plugin.entitledSlot(player, homeSlot) && !hasStoredHome) {
            player.closeInventory();
            plugin.sendLockedHomeUpsell(player);
            return;
        }
        if (!hasStoredHome) {
            try {
                HomeData created = homesService.setHome(player, homeSlot);
                plugin.message(player, "home-created", Map.of("home", created.name()));
            } catch (HomesStorageException exception) {
                player.closeInventory();
                plugin.storageUnavailable(player);
                return;
            }
        }
        openDetail(player, homeSlot);
    }

    private void handleDetailClick(Player player, int slot, int rawSlot) {
        if (rawSlot == plugin.getConfig().getInt("fallback-gui.detail.teleport-slot", 10)) {
            player.closeInventory();
            plugin.teleportToHome(player, slot);
            return;
        }
        if (rawSlot == plugin.getConfig().getInt("fallback-gui.detail.rename-slot", 12)) {
            player.closeInventory();
            plugin.message(player, "rename-help", Map.of("slot", String.valueOf(slot)));
            return;
        }
        if (rawSlot == plugin.getConfig().getInt("fallback-gui.detail.delete-slot", 14)) {
            openDeleteConfirm(player, slot);
            return;
        }
        if (rawSlot == plugin.getConfig().getInt("fallback-gui.detail.back-slot", 22)) {
            openList(player);
        }
    }

    private void handleDeleteConfirmClick(Player player, int slot, int rawSlot) {
        if (rawSlot == plugin.getConfig().getInt("fallback-gui.delete.confirm-slot", 11)) {
            try {
                homesService.delete(player.getUniqueId(), slot).ifPresentOrElse(deleted -> plugin.message(player, "home-deleted", Map.of("home", deleted.name())), () -> plugin.message(player, "home-missing"));
            } catch (HomesStorageException exception) {
                player.closeInventory();
                plugin.storageUnavailable(player);
                return;
            }
            openList(player);
            return;
        }
        if (rawSlot == plugin.getConfig().getInt("fallback-gui.delete.cancel-slot", 15)) {
            openDetail(player, slot);
        }
    }

    private void handleAdminListClick(Player player, HomeMenuHolder holder, int rawSlot) {
        if (holder.ownerUuid() == null) {
            player.closeInventory();
            return;
        }
        List<Integer> slots = homeSlots();
        int index = slots.indexOf(rawSlot);
        if (index < 0) {
            return;
        }
        List<HomeData> homes = homesService.homes(holder.ownerUuid()).values().stream()
                .sorted(Comparator.comparingInt(HomeData::slot))
                .toList();
        if (index >= homes.size()) {
            return;
        }
        player.closeInventory();
        plugin.teleportAdminToHome(player, holder.ownerUuid(), holder.ownerName(), homes.get(index).slot());
    }

    private void fill(Inventory inventory) {
        if (!plugin.getConfig().getBoolean("fallback-gui.filler.enabled", true)) {
            return;
        }
        ItemStack filler = item(material("fallback-gui.filler.material", Material.GRAY_STAINED_GLASS_PANE), plugin.getConfig().getString("fallback-gui.filler.name", " "), List.of());
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            inventory.setItem(slot, filler);
        }
    }

    private ItemStack item(Material material, String name, List<String> lore) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(legacy(name));
        meta.lore(ConfiguredLore.renderItems(lore, Map.of()));
        stack.setItemMeta(meta);
        return stack;
    }

    private List<Integer> homeSlots() {
        List<Integer> slots = plugin.getConfig().getIntegerList("fallback-gui.home-slots");
        return slots.isEmpty() ? List.of(10, 11, 12, 13, 14) : slots;
    }

    private int size() {
        int size = plugin.getConfig().getInt("fallback-gui.size", 27);
        return Math.max(9, Math.min(54, ((size + 8) / 9) * 9));
    }

    private Material material(String path, Material fallback) {
        Material material = Material.matchMaterial(plugin.getConfig().getString(path, fallback.name()));
        if (material == null) {
            plugin.getLogger().warning("Invalid material in config at " + path + ".");
            return fallback;
        }
        return material;
    }

    private String replace(String input, HomeData home) {
        return ConfigText.legacySection(input, Map.of(
                "home", home.name(),
                "slot", String.valueOf(home.slot())));
    }

    private static Component legacy(String input) {
        String value = input == null ? "" : input;
        Component parsed = value.indexOf('§') >= 0
                ? LEGACY_SECTION.deserialize(value)
                : ConfigText.item(value, Map.of());
        return parsed.decoration(TextDecoration.ITALIC, false);
    }
}
