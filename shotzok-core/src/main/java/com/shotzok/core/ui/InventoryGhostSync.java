package com.shotzok.core.ui;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.plugin.Plugin;

/**
 * Clears ghost items left on the cursor after a cancelled inventory action.
 *
 * <p>The client predicts inventory actions locally. Cancelling one server-side
 * correctly prevents the item from moving, but the client is not always told,
 * so rapid clicking leaves a phantom stack rendered on the cursor. Nothing is
 * duplicated - the server never moved the item, and the ghost disappears on the
 * next full window update - but until then it looks like a real item and can be
 * clicked at.
 *
 * <p>ShotzokCore cancels clicks in every menu and in the Sell, Auction and
 * Bounty barriers, including clicks in the player's own inventory and ender
 * chest, so this is handled once here rather than in each of the twenty-odd
 * menus. Listening at MONITOR means the decision to cancel has already been
 * made by whoever owns the menu; this only repairs the client's view of it.
 *
 * <p>At most one resync is scheduled per player per tick, so holding down the
 * mouse costs one window update per tick rather than one per click.
 */
public final class InventoryGhostSync implements Listener {
    private final Plugin plugin;
    private final Set<UUID> scheduled = new HashSet<>();

    public InventoryGhostSync(Plugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onClick(InventoryClickEvent event) {
        resyncIfCancelled(event.getWhoClicked(), event.isCancelled());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDrag(InventoryDragEvent event) {
        resyncIfCancelled(event.getWhoClicked(), event.isCancelled());
    }

    private void resyncIfCancelled(HumanEntity who, boolean cancelled) {
        if (!cancelled || !(who instanceof Player player)) {
            return;
        }
        UUID playerId = player.getUniqueId();
        // Events are fired on the main thread, so this set needs no locking.
        if (!scheduled.add(playerId)) {
            return;
        }
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            scheduled.remove(playerId);
            if (player.isOnline()) {
                player.updateInventory();
            }
        });
    }
}
