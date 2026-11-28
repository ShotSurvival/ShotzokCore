package com.shotzok.core;

import java.util.UUID;
import java.util.function.Predicate;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityShootBowEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.*;
import org.bukkit.inventory.Inventory;

/** Holds items still while a durable inventory transfer remains unresolved. */
public final class PlayerInventoryBarrier implements Listener {
    private final Predicate<UUID> blocked;
    private final Predicate<UUID> allowedTeleport;
    public PlayerInventoryBarrier(Predicate<UUID> blocked) { this(blocked, id -> false); }
    public PlayerInventoryBarrier(Predicate<UUID> blocked, Predicate<UUID> allowedTeleport) {
        this.blocked = blocked;
        this.allowedTeleport = allowedTeleport;
    }
    private boolean blocked(Player player) { return blocked.test(player.getUniqueId()); }
    private boolean blocked(Inventory inventory) {
        return inventory != null && inventory.getHolder(false) instanceof Player player && blocked(player);
    }
    private void block(PlayerEvent event) {
        if (event instanceof Cancellable cancellable && blocked(event.getPlayer())) cancellable.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void click(InventoryClickEvent event) {
        if (blocked.test(event.getWhoClicked().getUniqueId()) || blocked(event.getView().getTopInventory())) event.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.HIGHEST)
    public void drag(InventoryDragEvent event) {
        if (blocked.test(event.getWhoClicked().getUniqueId()) || blocked(event.getView().getTopInventory())) event.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.HIGHEST)
    public void open(InventoryOpenEvent event) {
        if (blocked.test(event.getPlayer().getUniqueId()) || blocked(event.getInventory())) event.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.HIGHEST) public void drop(PlayerDropItemEvent event) { block(event); }
    @EventHandler(priority = EventPriority.HIGHEST) public void swap(PlayerSwapHandItemsEvent event) { block(event); }
    @EventHandler(priority = EventPriority.HIGHEST) public void interact(PlayerInteractEvent event) { block(event); }
    @EventHandler(priority = EventPriority.HIGHEST) public void interactEntity(PlayerInteractEntityEvent event) { block(event); }
    @EventHandler(priority = EventPriority.HIGHEST) public void interactAtEntity(PlayerInteractAtEntityEvent event) { block(event); }
    @EventHandler(priority = EventPriority.HIGHEST) public void armorStand(PlayerArmorStandManipulateEvent event) { block(event); }
    @EventHandler(priority = EventPriority.HIGHEST) public void consume(PlayerItemConsumeEvent event) { block(event); }
    @EventHandler(priority = EventPriority.HIGHEST) public void editBook(PlayerEditBookEvent event) { block(event); }
    @EventHandler(priority = EventPriority.HIGHEST) public void itemDamage(PlayerItemDamageEvent event) { block(event); }
    @EventHandler(priority = EventPriority.HIGHEST) public void itemMend(PlayerItemMendEvent event) { block(event); }
    @EventHandler(priority = EventPriority.HIGHEST) public void command(PlayerCommandPreprocessEvent event) { block(event); }
    @EventHandler(priority = EventPriority.HIGHEST) public void teleport(PlayerTeleportEvent event) {
        if (!allowedTeleport.test(event.getPlayer().getUniqueId())) block(event);
    }
    @EventHandler(priority = EventPriority.HIGHEST) public void move(PlayerMoveEvent event) {
        if (blocked(event.getPlayer())) event.setTo(event.getFrom());
    }
    @EventHandler(priority = EventPriority.HIGHEST) public void breakBlock(BlockBreakEvent event) {
        if (blocked(event.getPlayer())) event.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.HIGHEST) public void placeBlock(BlockPlaceEvent event) {
        if (blocked(event.getPlayer())) event.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.HIGHEST) public void pickup(EntityPickupItemEvent event) {
        if (event.getEntity() instanceof Player player && blocked(player)) event.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.HIGHEST) public void shoot(EntityShootBowEvent event) {
        if (event.getEntity() instanceof Player player && blocked(player)) {
            event.setCancelled(true);
            event.setConsumeItem(false);
        }
    }
    @EventHandler(priority = EventPriority.HIGHEST) public void damage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player player && blocked(player)) event.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.HIGHEST) public void attack(EntityDamageByEntityEvent event) {
        if (event.getDamager() instanceof Player player && blocked(player)) event.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.HIGHEST) public void death(PlayerDeathEvent event) {
        if (blocked(event.getEntity())) {
            event.setKeepInventory(true);
            event.getDrops().clear();
        }
    }
}
