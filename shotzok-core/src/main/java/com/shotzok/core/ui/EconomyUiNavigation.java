package com.shotzok.core.ui;

import java.util.function.BooleanSupplier;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.plugin.Plugin;

/** Main-thread guard against replacing an inventory opened after a UI flow ended. */
public final class EconomyUiNavigation {
    private EconomyUiNavigation() {
    }

    public static boolean isOrdinaryPlayerView(Player player) {
        InventoryType type = player.getOpenInventory().getTopInventory().getType();
        return type == InventoryType.CRAFTING || type == InventoryType.CREATIVE;
    }

    /** Escape returns next tick; programmatic transitions, death and disconnect never do. */
    public static void returnAfterPlayerClose(Plugin plugin, InventoryCloseEvent event,
            BooleanSupplier stillRequested, BooleanSupplier ready, Runnable returnAction) {
        if (event.getReason() != InventoryCloseEvent.Reason.PLAYER
                || !(event.getPlayer() instanceof Player player) || !plugin.isEnabled()) return;
        Bukkit.getScheduler().runTask(plugin,
                () -> returnWhenReady(plugin, player, stillRequested, ready, returnAction));
    }

    private static void returnWhenReady(Plugin plugin, Player player,
            BooleanSupplier stillRequested, BooleanSupplier ready, Runnable returnAction) {
        if (!plugin.isEnabled() || !player.isOnline() || player.isDead()
                || !stillRequested.getAsBoolean() || !isOrdinaryPlayerView(player)) return;
        if (ready.getAsBoolean()) {
            returnAction.run();
        } else {
            // An in-flight durable delivery may temporarily forbid opening any inventory.
            Bukkit.getScheduler().runTaskLater(plugin,
                    () -> returnWhenReady(plugin, player, stillRequested, ready, returnAction), 1L);
        }
    }
}
