package com.shotzok.economy.bank;

import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

/** Gradually restyles loose cash already in use, without replacing its bearer claims. */
final class CashPresentation {
    private final ShotzokBankModule bank;
    private int scanIndex;

    CashPresentation(ShotzokBankModule bank) { this.bank = bank; }

    /** One online player's accessible storage per second; pending cash transfers are never touched. */
    void scanOne() {
        List<Player> players = List.copyOf(Bukkit.getOnlinePlayers());
        if (players.isEmpty()) return;
        Player player = players.get(Math.floorMod(scanIndex++, players.size()));
        if (bank.blocked(player.getUniqueId())) return;
        boolean glint = bank.config().cashGlint();
        refresh(player.getInventory(), glint);
        refresh(player.getEnderChest(), glint);
        ItemStack cursor = player.getItemOnCursor();
        ItemStack updatedCursor = CashItems.withGlint(cursor, glint);
        if (updatedCursor != cursor) player.setItemOnCursor(updatedCursor);
        var view = player.getOpenInventory();
        if (view == null) return;
        Inventory top = view.getTopInventory();
        if (top.getType() != InventoryType.PLAYER && top.getType() != InventoryType.ENDER_CHEST
                && CashGuards.cashStorage(top)) refresh(top, glint);
    }

    private static void refresh(Inventory inventory, boolean glint) {
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            ItemStack item = inventory.getItem(slot);
            ItemStack updated = CashItems.withGlint(item, glint);
            if (updated != item) inventory.setItem(slot, updated);
        }
    }
}
