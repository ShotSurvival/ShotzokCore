package com.shotzok.tpa;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;

final class TpaComposerMenu implements Listener {
    private final ShotzokTpaPlugin plugin;

    TpaComposerMenu(ShotzokTpaPlugin plugin) {
        this.plugin = plugin;
    }

    void open(Player player, TpaType type) {
        open(player, type, 0, null);
    }

    private void open(Player viewer, TpaType type, int requestedPage, UUID selected) {
        List<Player> players = onlineTargets(viewer);
        List<Integer> slots = playerSlots();
        int maxPage = Math.max(1, (players.size() + slots.size() - 1) / slots.size());
        int page = Math.max(0, Math.min(requestedPage, maxPage - 1));
        TpaComposerHolder holder = new TpaComposerHolder(type, page, selected);
        Inventory inventory = Bukkit.createInventory(holder, menuSize(), plugin.component(
                plugin.string("composer-fallback.title", "&8Teleport Request &7(%page%/%max_page%)"),
                Map.of("page", String.valueOf(page + 1), "max_page", String.valueOf(maxPage))));
        holder.setInventory(inventory);
        fill(inventory);

        int offset = page * slots.size();
        for (int index = 0; index < slots.size() && offset + index < players.size(); index++) {
            Player target = players.get(offset + index);
            int slot = slots.get(index);
            holder.playersBySlot().put(slot, target.getUniqueId());
            inventory.setItem(slot, playerHead(target, target.getUniqueId().equals(selected)));
        }
        if (players.isEmpty()) {
            int slot = plugin.integer("composer-fallback.empty-slot", 22);
            inventory.setItem(slot, configuredItem("composer-fallback.empty-item", Map.of()));
        }

        inventory.setItem(plugin.integer("composer-fallback.direction-slot", 47), configuredItem(
                "composer-fallback.direction-item",
                Map.of("direction", direction(type))));
        inventory.setItem(plugin.integer("composer-fallback.close-slot", 49), configuredItem("composer-fallback.close-item", Map.of()));
        inventory.setItem(plugin.integer("composer-fallback.send-slot", 51), configuredItem(
                "composer-fallback.send-item",
                Map.of("player", selectedName(selected), "direction", direction(type))));
        if (page > 0) {
            inventory.setItem(plugin.integer("composer-fallback.previous-slot", 45), configuredItem("composer-fallback.previous-item", Map.of()));
        }
        if (page + 1 < maxPage) {
            inventory.setItem(plugin.integer("composer-fallback.next-slot", 53), configuredItem("composer-fallback.next-item", Map.of()));
        }
        viewer.openInventory(inventory);
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (!(event.getView().getTopInventory().getHolder() instanceof TpaComposerHolder holder)) {
            return;
        }
        event.setCancelled(true);
        int slot = event.getRawSlot();
        if (slot < 0 || slot >= event.getView().getTopInventory().getSize()) {
            return;
        }
        UUID selectedPlayer = holder.playersBySlot().get(slot);
        if (selectedPlayer != null) {
            open(player, holder.type(), holder.page(), selectedPlayer);
            return;
        }
        if (slot == plugin.integer("composer-fallback.direction-slot", 47)) {
            TpaType switched = holder.type() == TpaType.TPA ? TpaType.TPA_HERE : TpaType.TPA;
            open(player, switched, holder.page(), holder.selectedPlayer());
            return;
        }
        if (slot == plugin.integer("composer-fallback.close-slot", 49)) {
            player.closeInventory();
            return;
        }
        if (slot == plugin.integer("composer-fallback.previous-slot", 45) && holder.page() > 0) {
            open(player, holder.type(), holder.page() - 1, holder.selectedPlayer());
            return;
        }
        if (slot == plugin.integer("composer-fallback.next-slot", 53)) {
            open(player, holder.type(), holder.page() + 1, holder.selectedPlayer());
            return;
        }
        if (slot != plugin.integer("composer-fallback.send-slot", 51)) {
            return;
        }
        if (holder.selectedPlayer() == null) {
            plugin.feedback(player, "select-player", Map.of());
            return;
        }
        Player target = Bukkit.getPlayer(holder.selectedPlayer());
        player.closeInventory();
        plugin.beginRequest(player, holder.type(), target == null ? "" : target.getName());
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        Inventory top = event.getView().getTopInventory();
        if (top.getHolder() instanceof TpaComposerHolder
                && event.getRawSlots().stream().anyMatch(slot -> slot >= 0 && slot < top.getSize())) {
            event.setCancelled(true);
        }
    }

    private List<Player> onlineTargets(Player viewer) {
        return new ArrayList<>(Bukkit.getOnlinePlayers().stream()
                .filter(player -> !player.getUniqueId().equals(viewer.getUniqueId()))
                .filter(player -> TpaVisibility.reachable(viewer, player))
                .sorted(java.util.Comparator.comparing(Player::getName, String.CASE_INSENSITIVE_ORDER))
                .toList());
    }

    private ItemStack playerHead(Player player, boolean selected) {
        Map<String, String> replacements = Map.of(
                "player", player.getName(),
                "selected", selected ? plugin.string("composer-fallback.selected", "&aSelected") : plugin.string("composer-fallback.not-selected", "&7Click to select"));
        ItemStack stack = item(Material.PLAYER_HEAD,
                selected ? plugin.string("composer-fallback.player-item.selected-name", "&a%player%") : plugin.string("composer-fallback.player-item.name", "&f%player%"),
                plugin.strings("composer-fallback.player-item.lore"), replacements);
        if (stack.getItemMeta() instanceof SkullMeta skull) {
            skull.setOwningPlayer(player);
            stack.setItemMeta(skull);
        }
        return stack;
    }

    private ItemStack configuredItem(String path, Map<String, String> replacements) {
        Material material = Material.matchMaterial(plugin.string(path + ".material", "BARRIER"));
        return item(material == null ? Material.BARRIER : material,
                plugin.string(path + ".name", " "), plugin.strings(path + ".lore"), replacements);
    }

    private ItemStack item(Material material, String name, List<String> lore, Map<String, String> replacements) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(plugin.component(name, replacements));
        List<Component> rendered = plugin.renderLore(lore, replacements, true);
        if (!rendered.isEmpty()) {
            meta.lore(rendered);
        }
        stack.setItemMeta(meta);
        return stack;
    }

    private void fill(Inventory inventory) {
        if (!plugin.bool("composer-fallback.filler.enabled", false)) {
            return;
        }
        ItemStack filler = configuredItem("composer-fallback.filler", Map.of());
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            inventory.setItem(slot, filler);
        }
    }

    private String direction(TpaType type) {
        return type == TpaType.TPA
                ? plugin.string("composer-fallback.direction-tpa", "Teleport to player")
                : plugin.string("composer-fallback.direction-tpahere", "Teleport player to me");
    }

    private String selectedName(UUID selected) {
        Player player = selected == null ? null : Bukkit.getPlayer(selected);
        return player == null ? plugin.string("composer-fallback.no-selection", "No player selected") : player.getName();
    }

    private List<Integer> playerSlots() {
        List<Integer> configured = plugin.integers("composer-fallback.player-slots");
        return configured.isEmpty() ? List.of(10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23, 24, 25, 28, 29, 30, 31, 32, 33, 34) : configured;
    }

    private int menuSize() {
        int requested = plugin.integer("composer-fallback.size", 54);
        return Math.max(9, Math.min(54, ((requested + 8) / 9) * 9));
    }
}
