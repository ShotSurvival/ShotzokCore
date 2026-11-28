package com.shotzok.economy.bank;

import com.shotzok.core.ShotzokCorePlugin;
import java.util.*;
import java.util.function.Supplier;
import org.bukkit.*;
import org.bukkit.block.Container;
import org.bukkit.block.DoubleChest;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.BlockDispenseEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.entity.*;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.*;

/** Cash gameplay restrictions plus bounded, live-location duplicate observations. */
final class CashGuards implements Listener {
    private final ShotzokBankModule bank;
    private final ShotzokCorePlugin plugin;
    private final LinkedHashMap<UUID, List<Sighting>> sightings = new LinkedHashMap<>();
    private final Map<UUID, Long> flagged = new HashMap<>();
    private final Map<UUID, Long> dropped = new HashMap<>();
    private final ArrayDeque<Root> pending = new ArrayDeque<>();
    private int scanIndex;
    private int work;
    CashGuards(ShotzokBankModule bank, ShotzokCorePlugin plugin) { this.bank = bank; this.plugin = plugin; }

    /*
     * Observations one scanOne() call may make. A scan whose storage holds more
     * (many full shulkers, or bundles inside them) yields between top-level slots
     * and resumes on the next call, so one second of scanning costs at most this
     * much plus one slot's contents. Spreading a scan changes nothing about what a
     * flag means: every flag re-reads the earlier location live, so it still needs
     * both copies present at the same moment.
     */
    static final int SCAN_BUDGET = 1_024;

    void scanOne() {
        if (pending.isEmpty()) queueNextPlayer();
        work = 0;
        while (work < SCAN_BUDGET && !pending.isEmpty()) {
            Root root = pending.poll();
            if (bank.blocked(root.owner())) continue;
            observe(root.location(), root.source(), 0);
        }
        long now = System.currentTimeMillis(); flagged.entrySet().removeIf(entry -> now - entry.getValue() > 300_000);
        while (sightings.size() > 20_000) sightings.remove(sightings.keySet().iterator().next());
    }

    /** Whether part of a player's scan is still waiting for the next call. */
    boolean scanPending() { return !pending.isEmpty(); }

    private void queueNextPlayer() {
        var players = List.copyOf(Bukkit.getOnlinePlayers()); if (players.isEmpty()) return;
        Player player = players.get(Math.floorMod(scanIndex++, players.size()));
        UUID owner = player.getUniqueId();
        if (bank.blocked(owner)) return;
        queueInventory(owner, player.getInventory(), "player:" + owner, () -> player.isOnline());
        pending.add(new Root(owner, "cursor:" + owner, () -> player.isOnline() ? player.getItemOnCursor() : null));
        queueInventory(owner, player.getEnderChest(), "ender:" + owner, () -> player.isOnline());
        Inventory top = player.getOpenInventory().getTopInventory();
        // Personal storage is observed through its owner above. An open ender
        // chest or staff invsee/ecsee view aliases those same slots, even when
        // Bukkit supplies a location or a different inventory wrapper.
        InventoryType type = top.getType();
        if (type != InventoryType.PLAYER && type != InventoryType.ENDER_CHEST
                && storage(type) && top.getLocation() != null) {
            // Chest boats and storage minecarts report CHEST with the entity's live
            // location; a moving entity keeps one identity instead of one per block.
            if (top.getHolder(false) instanceof Entity entity) {
                queueInventory(owner, top, containerKey(top),
                        () -> entity.isValid() && player.getOpenInventory().getTopInventory() == top);
            } else {
                Location location = top.getLocation();
                queueInventory(owner, top, containerKey(top),
                        () -> location.getWorld().isChunkLoaded(location.getBlockX() >> 4, location.getBlockZ() >> 4)
                                && player.getOpenInventory().getTopInventory() == top);
            }
        }
    }

    /** Entity-held storage is keyed by entity UUID; block storage by its block position. */
    static String containerKey(Inventory top) {
        if (top.getHolder(false) instanceof Entity entity) return "container:entity:" + entity.getUniqueId();
        Location location = top.getLocation();
        return "container:" + location.getWorld().getUID() + ":" + location.getBlockX() + ":" + location.getBlockY() + ":" + location.getBlockZ();
    }

    private void queueInventory(UUID owner, Inventory inventory, String prefix, java.util.function.BooleanSupplier live) {
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            int index = slot;
            pending.add(new Root(owner, prefix + ":" + slot, () -> live.getAsBoolean() ? inventory.getItem(index) : null));
        }
    }

    private void observe(String location, Supplier<ItemStack> source, int depth) {
        observe(location, source, source.get(), depth);
    }

    /*
     * item is what source returned during this scan. Each container is decoded
     * once and its children are handed down, instead of every child re-reading
     * and re-decoding its parent (27 times per shulker per scan before). The
     * source is kept only for later: a sighting stores it so that a copy found
     * elsewhere re-reads this location live before anything is flagged.
     */
    private void observe(String location, Supplier<ItemStack> source, ItemStack item, int depth) {
        if (depth > 4) return;
        work++;
        if (item == null || item.getType().isAir()) return;
        var tokens = CashItems.claims(item);
        List<CashToken> duplicates = new ArrayList<>();
        String otherLocation = "";
        if (tokens.isPresent()) for (CashToken cash : tokens.get()) {
            List<Sighting> seen = sightings.computeIfAbsent(cash.serial(), ignored -> new ArrayList<>());
            seen.removeIf(old -> old.location().equals(location) || !matches(old.source(), cash));
            if (!CashItems.validAmount(item, tokens.get()) || !seen.isEmpty()) {
                if (!flagged.containsKey(cash.serial())) {
                    flagged.put(cash.serial(), System.currentTimeMillis());
                    duplicates.add(cash);
                    otherLocation = seen.isEmpty() ? " (item count does not match bill identities)" : " and " + seen.getFirst().location();
                }
            }
            if (seen.size() < 4) seen.add(new Sighting(location, source));
        }
        if (!duplicates.isEmpty()) bank.flagStack(duplicates, "DUPLICATE", "Simultaneous copies observed at " + location + otherLocation);
        if (depth == 4) return; // Children would be past the depth limit.
        List<ItemStack> children = CashItems.contents(item);
        boolean copies = item.getAmount() > 1;
        for (int i = 0; i < children.size(); i++) {
            ItemStack child = children.get(i);
            if (child == null || child.getType().isAir()) continue;
            int index = i;
            observe(location + "/" + index, () -> child(source.get(), index), child, depth + 1);
            // A stacked container holds each of its children once per item.
            if (copies) observe(location + "/copy/" + index, () -> {
                var parent = source.get(); return parent == null || parent.getAmount() < 2 ? null : child(parent, index);
            }, child, depth + 1);
        }
    }
    private boolean matches(Supplier<ItemStack> source, CashToken cash) {
        try { return CashItems.claims(source.get()).filter(tokens -> tokens.contains(cash)).isPresent(); }
        catch (RuntimeException stale) { return false; }
    }
    /** Live re-read of one child, used only when confirming a suspected duplicate. */
    private static ItemStack child(ItemStack parent, int index) {
        var current = CashItems.contents(parent); return index < current.size() ? current.get(index) : null;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void portal(EntityPortalEvent event) {
        if (bank.config().yaml().getBoolean("cash.block-dropped-portals") && event.getEntity() instanceof Item item
                && CashItems.contains(item.getItemStack())) event.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void drop(PlayerDropItemEvent event) {
        if (!CashItems.contains(event.getItemDrop().getItemStack())) return;
        if (!allowDrop(event.getPlayer())) {
            event.setCancelled(true);
            bank.message(event.getPlayer(), "drop-cooldown");
        }
    }
    boolean allowDrop(Player player) {
        long now = System.nanoTime(); long delay = bank.config().yaml().getInt("cash.drop-delay-millis") * 1_000_000L;
        Long last = dropped.get(player.getUniqueId());
        if (last != null && now - last < delay) return false;
        dropped.put(player.getUniqueId(), now); return true;
    }
    @EventHandler public void quit(PlayerQuitEvent event) { dropped.remove(event.getPlayer().getUniqueId()); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void spawn(ItemSpawnEvent event) {
        UUID id = event.getEntity().getUniqueId();
        Bukkit.getScheduler().runTask(plugin, () -> observe("item:" + id, () -> {
            var entity = Bukkit.getEntity(id); return entity instanceof Item item && item.isValid() ? item.getItemStack() : null;
        }, 0));
    }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void merge(ItemMergeEvent event) {
        if (CashItems.contains(event.getEntity().getItemStack()) || CashItems.contains(event.getTarget().getItemStack())) event.setCancelled(true);
    }
    // PAPER right-clicks in air are predicted as cancelled by vanilla. They must
    // still reach the inventory-only deposit path; cash never activates the block/item.
    @EventHandler(priority = EventPriority.HIGHEST)
    public void interact(PlayerInteractEvent event) {
        if (!CashItems.marked(event.getItem())) return;
        event.setCancelled(true);
        if (event.getHand() != EquipmentSlot.HAND) return;
        if (event.getAction() == org.bukkit.event.block.Action.RIGHT_CLICK_AIR
                || event.getAction() == org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK) {
            bank.depositHeldFromClick(event.getPlayer());
        } else bank.message(event.getPlayer(), "restricted");
    }
    /*
     * Item frames, allays and armor stands copy one item of the held stack (with its
     * full identity list) and shrink the hand by one, so both pieces would carry every
     * bill. Cash never enters an entity: entities follow the same rule as the block
     * interaction above. PlayerInteractAtEntityEvent and PlayerArmorStandManipulateEvent
     * have their own handler lists, so each is guarded explicitly.
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void interactEntity(PlayerInteractEntityEvent event) { refuseHeld(event.getPlayer(), event.getHand(), event, true); }
    // The client follows INTERACT_AT with INTERACT, so only the latter explains the refusal.
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void interactAtEntity(PlayerInteractAtEntityEvent event) { refuseHeld(event.getPlayer(), event.getHand(), event, false); }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void armorStand(PlayerArmorStandManipulateEvent event) {
        if (CashItems.contains(event.getPlayerItem())) { event.setCancelled(true); bank.message(event.getPlayer(), "restricted"); }
    }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void itemFrame(io.papermc.paper.event.player.PlayerItemFrameChangeEvent event) {
        if (event.getAction() == io.papermc.paper.event.player.PlayerItemFrameChangeEvent.ItemFrameChangeAction.PLACE
                && CashItems.contains(event.getItemStack())) { event.setCancelled(true); bank.message(event.getPlayer(), "restricted"); }
    }
    void refuseHeld(Player player, EquipmentSlot hand, Cancellable event, boolean explain) {
        if (hand == null || !CashItems.contains(player.getInventory().getItem(hand))) return;
        event.setCancelled(true);
        if (explain && hand == EquipmentSlot.HAND) bank.message(player, "restricted");
    }
    /*
     * Copper golems split up to 16 items off a copper-chest stack without firing an
     * inventory move event, which would copy the whole identity list. They may not use
     * a container that holds cash, either as a source or as a destination.
     */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void golemTarget(io.papermc.paper.event.entity.ItemTransportingEntityValidateTargetEvent event) {
        if (event.isAllowed() && containsCash(event.getBlock())) event.setAllowed(false);
    }
    static boolean containsCash(org.bukkit.block.Block block) {
        if (!(block.getState(false) instanceof Container container)) return false;
        for (ItemStack item : container.getInventory().getContents()) if (CashItems.contains(item)) return true;
        return false;
    }
    /*
     * A destroyed container spills its contents through vanilla's random 10-30 item
     * split, and every piece keeps the whole bill identity list with a smaller count:
     * the pieces cannot be picked up and look like duplicates. Once the break is final
     * (MONITOR, not cancelled), cash is taken out and dropped whole, one entity per
     * stack, so vanilla only spills the rest. Shulker boxes keep their contents inside
     * the dropped item and are left alone.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void containerBreak(org.bukkit.event.block.BlockBreakEvent event) { rescueCash(event.getBlock()); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void entityExplosion(EntityExplodeEvent event) { event.blockList().forEach(this::rescueCash); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void blockExplosion(org.bukkit.event.block.BlockExplodeEvent event) { event.blockList().forEach(this::rescueCash); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void vehicleDestroyed(org.bukkit.event.vehicle.VehicleDestroyEvent event) {
        if (event.getVehicle() instanceof InventoryHolder holder) rescueCash(holder.getInventory(), event.getVehicle().getLocation());
    }
    void rescueCash(org.bukkit.block.Block block) {
        if (!(block.getState(false) instanceof Container container) || container instanceof org.bukkit.block.ShulkerBox) return;
        // One half of a double chest spills only its own 27 slots.
        Inventory inventory = container instanceof org.bukkit.block.Chest chest ? chest.getBlockInventory() : container.getInventory();
        rescueCash(inventory, block.getLocation().add(0.5, 0.5, 0.5));
    }
    static void rescueCash(Inventory inventory, Location at) {
        if (inventory == null || at.getWorld() == null) return;
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            ItemStack item = inventory.getItem(slot);
            if (!CashItems.marked(item)) continue;
            inventory.setItem(slot, null);
            at.getWorld().dropItemNaturally(at, item);
        }
    }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void dispense(BlockDispenseEvent event) { if (CashItems.contains(event.getItem())) event.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void piston(BlockPistonExtendEvent event) {
        if (event.getBlocks().stream().anyMatch(this::cashShulker)) event.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void piston(BlockPistonRetractEvent event) {
        if (event.getBlocks().stream().anyMatch(this::cashShulker)) event.setCancelled(true);
    }
    private boolean cashShulker(org.bukkit.block.Block block) {
        return block.getState() instanceof org.bukkit.block.ShulkerBox box
                && Arrays.stream(box.getInventory().getContents()).anyMatch(CashItems::contains);
    }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void creative(InventoryCreativeEvent event) {
        if (CashItems.contains(event.getCursor()) || CashItems.contains(event.getCurrentItem())) event.setCancelled(true);
    }
    @EventHandler public void anvil(PrepareAnvilEvent event) {
        if (CashItems.contains(event.getInventory().getFirstItem()) || CashItems.contains(event.getInventory().getSecondItem())) event.setResult(null);
        else if (event.getResult() != null && event.getResult().getType() == Material.valueOf(bank.config().text("cash.material"))
                && event.getResult().getItemMeta().hasDisplayName()) {
            var serializer = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText();
            String template = serializer.serialize(com.shotzok.core.text.ConfigText.parse(bank.config().text("cash.name")));
            String pattern = java.util.regex.Pattern.quote(template).replace("%value%", "\\E.+\\Q").replace("%denomination%", "\\E.+\\Q").replace("%bills%", "\\E[0-9]+\\Q");
            if (serializer.serialize(event.getResult().getItemMeta().displayName()).matches(pattern)) event.setResult(null);
        }
    }
    @EventHandler public void craft(PrepareItemCraftEvent event) {
        if (Arrays.stream(event.getInventory().getMatrix()).anyMatch(CashItems::contains)) event.getInventory().setResult(null);
    }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void move(InventoryMoveItemEvent event) {
        if (CashItems.contains(event.getItem()) && !cashStorage(event.getDestination())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void click(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        // The player's 2x2 crafting view shift-routes storage slots to the hotbar and back.
        if (CashStacks.shiftsWithinPlayerInventory(event)) return;
        if (Set.of(InventoryAction.PICKUP_ALL, InventoryAction.PICKUP_SOME, InventoryAction.PICKUP_HALF,
                InventoryAction.PICKUP_ONE, InventoryAction.COLLECT_TO_CURSOR, InventoryAction.DROP_ALL_CURSOR,
                InventoryAction.DROP_ONE_CURSOR, InventoryAction.DROP_ALL_SLOT, InventoryAction.DROP_ONE_SLOT,
                InventoryAction.NOTHING, InventoryAction.PICKUP_FROM_BUNDLE, InventoryAction.PICKUP_ALL_INTO_BUNDLE,
                InventoryAction.PICKUP_SOME_INTO_BUNDLE).contains(event.getAction())) return;
        Inventory top = event.getView().getTopInventory();
        ItemStack incoming = event.getCursor();
        if (event.isShiftClick() && event.getClickedInventory() == player.getInventory()) incoming = event.getCurrentItem();
        if (event.getClick() == ClickType.NUMBER_KEY && event.getHotbarButton() >= 0) incoming = player.getInventory().getItem(event.getHotbarButton());
        if (event.getClick() == ClickType.SWAP_OFFHAND) incoming = player.getInventory().getItemInOffHand();
        boolean entersTop = event.getRawSlot() >= 0 && event.getRawSlot() < top.getSize()
                || event.isShiftClick() && event.getClickedInventory() == player.getInventory();
        if (entersTop && !cashStorage(top) && CashItems.contains(incoming)) {
            event.setCancelled(true); bank.message(player, "restricted"); return;
        }
        if (top.getType() != InventoryType.ENDER_CHEST || !entersTop || !CashItems.contains(incoming)) return;
        // Bill gestures calculate the exact number transferred, including single-bill placement.
        if (CashItems.physical(incoming) && (event.isShiftClick()
                || (event.isLeftClick() || event.isRightClick()) && (event.getCurrentItem() == null
                || event.getCurrentItem().getType().isAir() || CashItems.physical(event.getCurrentItem())
                && sameDenomination(incoming, event.getCurrentItem())))) return;
        long total = total(top.getContents());
        long outgoing = event.getRawSlot() >= 0 && event.getRawSlot() < top.getSize()
                && Set.of(InventoryAction.SWAP_WITH_CURSOR, InventoryAction.HOTBAR_SWAP).contains(event.getAction())
                ? CashItems.value(event.getCurrentItem()) : 0;
        if (exceeds(total, outgoing, CashItems.value(incoming))) { event.setCancelled(true); limit(player); }
    }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void drag(InventoryDragEvent event) {
        Inventory top = event.getView().getTopInventory();
        if (!CashItems.contains(event.getOldCursor()) || event.getRawSlots().stream().noneMatch(slot -> slot < top.getSize())) return;
        if (!cashStorage(top)) { event.setCancelled(true); return; }
        if (CashItems.physical(event.getOldCursor())) return; // CashStacks refuses multi-slot cash drags outright.
        if (top.getType() != InventoryType.ENDER_CHEST) return;
        ItemStack[] after = top.getContents();
        event.getNewItems().forEach((slot, item) -> { if (slot < after.length) after[slot] = item; });
        if (total(after) > bank.config().enderLimit() && total(after) > total(top.getContents())) {
            event.setCancelled(true); if (event.getWhoClicked() instanceof Player player) limit(player);
        }
    }
    private void limit(Player player) { bank.message(player, "ender-limit", Map.of("limit", bank.format(bank.config().enderLimit()))); }
    private static boolean sameDenomination(ItemStack a, ItemStack b) {
        var first = CashItems.claims(a); var second = CashItems.claims(b);
        return first.isPresent() && second.isPresent() && first.get().getFirst().denominationCents() == second.get().getFirst().denominationCents();
    }
    private boolean exceeds(long current, long outgoing, long incoming) {
        try { return Math.addExact(Math.subtractExact(current, outgoing), incoming) > bank.config().enderLimit() && incoming > outgoing; }
        catch (ArithmeticException invalid) { return true; }
    }
    private static long total(ItemStack[] items) {
        long total = 0;
        for (var item : items) { try { total = Math.addExact(total, CashItems.value(item)); } catch (ArithmeticException invalid) { return Long.MAX_VALUE; } }
        return total;
    }
    /**
     * The one rule for where physical cash may live: real storage only. A plugin menu
     * such as /sell is also a CHEST, but it is backed by a custom holder rather than a
     * block or entity; cash gestures there re-partitioned bills the menu then no longer
     * recognised, so cash is refused in any inventory without a real storage holder.
     */
    static boolean cashStorage(Inventory inventory) {
        if (inventory == null || !storage(inventory.getType())) return false;
        InventoryType type = inventory.getType();
        if (type == InventoryType.PLAYER || type == InventoryType.ENDER_CHEST) return true;
        InventoryHolder holder = inventory.getHolder(false);
        return holder instanceof BlockInventoryHolder || holder instanceof DoubleChest || holder instanceof Entity;
    }
    private static boolean storage(InventoryType type) {
        return Set.of(InventoryType.CHEST, InventoryType.ENDER_CHEST, InventoryType.SHULKER_BOX,
                InventoryType.BARREL, InventoryType.HOPPER, InventoryType.DROPPER, InventoryType.DISPENSER,
                InventoryType.PLAYER).contains(type);
    }
    private record Sighting(String location, Supplier<ItemStack> source) { }
    /** One top-level slot of a queued scan, attributed to the player whose scan queued it. */
    private record Root(UUID owner, String location, Supplier<ItemStack> source) { }
}
