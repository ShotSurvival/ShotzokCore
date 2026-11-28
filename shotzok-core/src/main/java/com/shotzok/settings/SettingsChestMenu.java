package com.shotzok.settings;

import com.shotzok.core.text.ConfiguredLore;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/** Category-first chest fallback equivalent to the modern dialog. */
public final class SettingsChestMenu implements Listener {
    private final ShotzokSettingsPlugin plugin;
    private final SettingsController settingsController;

    public SettingsChestMenu(ShotzokSettingsPlugin plugin, SettingsController settingsController) {
        this.plugin = plugin;
        this.settingsController = settingsController;
    }

    public void open(Player player) {
        open(player, false);
    }

    public void open(Player player, boolean returnToMenu) {
        SettingsMenuHolder holder = new SettingsMenuHolder("", returnToMenu);
        Inventory inventory = Bukkit.createInventory(
                holder,
                size(),
                Text.legacy(plugin.getConfig().getString(
                        "fallback-gui.title", "&6Settings")));
        holder.setInventory(inventory);
        fill(inventory);
        List<String> categories = categories();
        List<Integer> slots = categorySlots();
        for (int index = 0; index < categories.size() && index < slots.size(); index++) {
            inventory.setItem(slots.get(index), categoryItem(categories.get(index)));
        }
        inventory.setItem(closeSlot(), control(
                returnToMenu ? Material.ARROW : Material.BARRIER,
                plugin.getConfig().getString(
                        returnToMenu
                                ? "fallback-gui.back-to-menu-name"
                                : "fallback-gui.close-name",
                        returnToMenu ? "&eBack to Menu" : "&cClose")));
        player.openInventory(inventory);
    }

    private void openCategory(Player player, String category, boolean returnToMenu) {
        SettingsMenuHolder holder = new SettingsMenuHolder(category, returnToMenu);
        String label = plugin.getConfig().getString(
                "settings-categories." + category + ".label", category);
        Inventory inventory = Bukkit.createInventory(
                holder,
                size(),
                Text.legacy(plugin.getConfig().getString(
                                "fallback-gui.category-title",
                                "&6Settings &8- &f%category%")
                        .replace("%category%", label)));
        holder.setInventory(inventory);
        fill(inventory);
        PlayerSettings settings = settingsController.settings(player);
        List<String> keys = categorySettings(category);
        List<Integer> slots = settingSlots();
        for (int index = 0; index < keys.size() && index < slots.size(); index++) {
            String key = keys.get(index);
            if (settingsController.supports(key)) {
                inventory.setItem(
                        slots.get(index),
                        settingItem(player, key, SettingsKeys.value(settings, key)));
            }
        }
        inventory.setItem(backSlot(), control(
                Material.ARROW,
                plugin.getConfig().getString("fallback-gui.back-name", "&eBack")));
        player.openInventory(inventory);
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)
                || !(event.getView().getTopInventory().getHolder()
                instanceof SettingsMenuHolder holder)) {
            return;
        }
        int slot = event.getRawSlot();
        int topSize = event.getView().getTopInventory().getSize();
        if (slot < 0) {
            return;
        }
        if (slot >= topSize) {
            event.setCancelled(event.isShiftClick()
                    || event.getAction()
                    == org.bukkit.event.inventory.InventoryAction.COLLECT_TO_CURSOR
                    || event.getAction()
                    == org.bukkit.event.inventory.InventoryAction.MOVE_TO_OTHER_INVENTORY);
            return;
        }
        event.setCancelled(true);
        if (holder.category().isBlank()) {
            if (slot == closeSlot()) {
                if (holder.returnToMenu()) {
                    plugin.openMainMenu(player);
                } else {
                    player.closeInventory();
                }
                return;
            }
            int index = categorySlots().indexOf(slot);
            List<String> categories = categories();
            if (index >= 0 && index < categories.size()) {
                openCategory(player, categories.get(index), holder.returnToMenu());
            }
            return;
        }
        if (slot == backSlot()) {
            open(player, holder.returnToMenu());
            return;
        }
        List<String> keys = categorySettings(holder.category());
        int index = settingSlots().indexOf(slot);
        if (index < 0 || index >= keys.size()) {
            return;
        }
        String key = keys.get(index);
        if (!settingsController.supports(key)) {
            return;
        }
        boolean enabled = settingsController.toggle(player, key);
        event.getView().getTopInventory().setItem(
                slot, settingItem(player, key, enabled));
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (!(event.getView().getTopInventory().getHolder()
                instanceof SettingsMenuHolder)) {
            return;
        }
        int topSize = event.getView().getTopInventory().getSize();
        if (event.getRawSlots().stream().anyMatch(slot -> slot < topSize)) {
            event.setCancelled(true);
        }
    }

    private ItemStack categoryItem(String category) {
        String path = "settings-categories." + category;
        Material configured = material(
                path + ".material", Material.COMPARATOR);
        ItemStack stack = new ItemStack(configured);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(Text.legacy(plugin.getConfig().getString(
                path + ".label", category)));
        meta.lore(ConfiguredLore.visibleLines(
                        plugin.getConfig().getStringList(path + ".lore")).stream()
                .map(Text::legacy).toList());
        stack.setItemMeta(meta);
        return stack;
    }

    private ItemStack settingItem(Player player, String key, boolean enabled) {
        Material material = !settingsController.unlocked(player, key)
                ? material("fallback-gui.locked-material", Material.RED_DYE)
                : com.shotzok.economy.bank.FundingPreferences.kind(key) != null
                ? material("settings." + key + ".material", Material.GOLD_INGOT)
                : enabled
                ? material("fallback-gui.enabled-material", Material.LIME_DYE)
                : material("fallback-gui.disabled-material", Material.GRAY_DYE);
        String text = plugin.getConfig().getString(
                        "dialog.button-format", "&f%label%: %state%")
                .replace("%label%", settingsController.label(key))
                .replace("%state%", settingsController.state(player, key, enabled));
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(Text.legacy(text));
        meta.lore(ConfiguredLore.visibleLines(plugin.getConfig().getStringList(
                        "fallback-gui.item-lore")).stream()
                .map(line -> line
                        .replace("%label%", settingsController.label(key))
                        .replace("%state%", settingsController.state(player, key, enabled)))
                .map(Text::legacy)
                .toList());
        stack.setItemMeta(meta);
        return stack;
    }

    private ItemStack control(Material material, String name) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(Text.legacy(name));
        stack.setItemMeta(meta);
        return stack;
    }

    private void fill(Inventory inventory) {
        if (!plugin.getConfig().getBoolean("fallback-gui.filler.enabled", true)) {
            return;
        }
        ItemStack filler = control(
                material("fallback-gui.filler.material",
                        Material.GRAY_STAINED_GLASS_PANE),
                plugin.getConfig().getString("fallback-gui.filler.name", " "));
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            inventory.setItem(slot, filler);
        }
    }

    private List<String> categories() {
        ConfigurationSection section =
                plugin.getConfig().getConfigurationSection("settings-categories");
        return section == null ? List.of() : new ArrayList<>(section.getKeys(false));
    }

    private List<String> categorySettings(String category) {
        return plugin.getConfig().getStringList(
                "settings-categories." + category + ".settings");
    }

    private List<Integer> categorySlots() {
        List<Integer> slots =
                plugin.getConfig().getIntegerList("fallback-gui.category-slots");
        List<Integer> configured = slots.isEmpty()
                ? List.of(10, 11, 12, 13, 14, 15, 16, 22)
                : slots.stream().filter(this::validContentSlot).distinct().toList();
        return ensureReachableSlots(configured, categories().size());
    }

    private List<Integer> settingSlots() {
        List<Integer> slots =
                plugin.getConfig().getIntegerList("fallback-gui.setting-slots");
        List<Integer> configured = slots.isEmpty()
                ? List.of(10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23, 24, 25)
                : slots.stream().filter(this::validContentSlot).distinct().toList();
        int maximum = categories().stream()
                .mapToInt(category -> categorySettings(category).size())
                .max().orElse(0);
        return ensureReachableSlots(configured, maximum);
    }

    private List<Integer> ensureReachableSlots(
            List<Integer> configured,
            int required
    ) {
        List<Integer> result = new ArrayList<>(configured);
        for (int slot = 9; result.size() < required && slot < size(); slot++) {
            if (validContentSlot(slot) && !result.contains(slot)) {
                result.add(slot);
            }
        }
        if (result.size() < required) {
            plugin.getLogger().warning(
                    "Settings chest layout has more entries than safe content slots; "
                            + "the affected category remains unavailable until config is repaired.");
        }
        return List.copyOf(result);
    }

    private boolean validContentSlot(int slot) {
        return slot >= 0 && slot < size() && slot != backSlot()
                && slot != closeSlot();
    }

    private int backSlot() {
        return validSlot(plugin.getConfig().getInt("fallback-gui.back-slot", 40), 40);
    }

    private int closeSlot() {
        return validSlot(plugin.getConfig().getInt("fallback-gui.close-slot", 40), 40);
    }

    private int validSlot(int value, int fallback) {
        return value >= 0 && value < size() ? value : Math.min(fallback, size() - 1);
    }

    private int size() {
        int size = plugin.getConfig().getInt("fallback-gui.size", 45);
        return Math.max(9, Math.min(54, ((size + 8) / 9) * 9));
    }

    private Material material(String path, Material fallback) {
        String value = plugin.getConfig().getString(path, fallback.name());
        try {
            return Material.valueOf(value);
        } catch (IllegalArgumentException exception) {
            plugin.getLogger().warning(
                    "Invalid material in config at " + path + ": " + value);
            return fallback;
        }
    }
}
