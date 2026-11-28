package com.shotzok.settings;

import com.shotzok.core.text.ConfiguredLore;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

public final class MainMenuChestMenu implements Listener {
    private final ShotzokSettingsPlugin plugin;
    private final MainMenuService menuService;

    public MainMenuChestMenu(ShotzokSettingsPlugin plugin, MainMenuService menuService) {
        this.plugin = plugin;
        this.menuService = menuService;
    }

    public void open(Player player) {
        MainMenuHolder holder = new MainMenuHolder();
        Inventory inventory = Bukkit.createInventory(holder, size(), Text.legacy(plugin.getConfig().getString("main-menu.fallback-gui.title", "&6ShotSurvival")));
        holder.setInventory(inventory);

        fill(inventory);
        for (MainMenuButton button : menuService.buttons()) {
            if (button.slot() >= 0 && button.slot() < inventory.getSize()) {
                inventory.setItem(button.slot(), item(button));
            }
        }
        player.openInventory(inventory);
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (!(event.getView().getTopInventory().getHolder() instanceof MainMenuHolder)) {
            return;
        }
        event.setCancelled(true);

        int slot = event.getRawSlot();
        if (slot < 0 || slot >= event.getView().getTopInventory().getSize()) {
            return;
        }

        for (MainMenuButton button : menuService.buttons()) {
            if (button.slot() == slot) {
                // Not closing here keeps the transition seamless: the command's own GUI
                // replaces this menu in-place instead of flashing back to the game first.
                menuService.execute(player, button);
                return;
            }
        }
    }

    private ItemStack item(MainMenuButton button) {
        ItemStack stack = new ItemStack(button.material());
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(Text.legacy(button.label()));
        meta.lore(ConfiguredLore.visibleLines(plugin.getConfig().getStringList(
                        "main-menu.fallback-gui.item-lore")).stream()
                .map(Text::legacy)
                .toList());
        stack.setItemMeta(meta);
        return stack;
    }

    private void fill(Inventory inventory) {
        if (!plugin.getConfig().getBoolean("main-menu.fallback-gui.filler.enabled", true)) {
            return;
        }
        ItemStack filler = new ItemStack(material("main-menu.fallback-gui.filler.material", Material.GRAY_STAINED_GLASS_PANE));
        ItemMeta meta = filler.getItemMeta();
        meta.displayName(Text.legacy(plugin.getConfig().getString("main-menu.fallback-gui.filler.name", " ")));
        filler.setItemMeta(meta);
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            inventory.setItem(slot, filler);
        }
    }

    private int size() {
        int size = plugin.getConfig().getInt("main-menu.fallback-gui.size", 27);
        return Math.max(9, Math.min(54, ((size + 8) / 9) * 9));
    }

    private Material material(String path, Material fallback) {
        String value = plugin.getConfig().getString(path, fallback.name());
        try {
            return Material.valueOf(value);
        } catch (IllegalArgumentException exception) {
            plugin.getLogger().warning("Invalid material in config at " + path + ": " + value);
            return fallback;
        }
    }
}
