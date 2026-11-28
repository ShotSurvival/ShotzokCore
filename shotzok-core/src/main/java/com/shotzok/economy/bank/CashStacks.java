package com.shotzok.economy.bank;

import com.shotzok.core.ShotzokCorePlugin;
import java.util.*;
import org.bukkit.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.inventory.*;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.BundleMeta;

/** Vanilla-style stack gestures partition existing bill identities. They never issue or redeem money. */
final class CashStacks implements Listener {
    private final ShotzokBankModule bank;
    private final ShotzokCorePlugin plugin;
    CashStacks(ShotzokBankModule bank, ShotzokCorePlugin plugin) { this.bank = bank; this.plugin = plugin; }

    private List<CashToken> read(ItemStack item) {
        if (!CashItems.physical(item)) return List.of();
        return CashItems.claims(item).filter(tokens -> CashItems.validAmount(item, tokens)).orElse(List.of());
    }
    private boolean empty(ItemStack item) { return item == null || item.getType().isAir(); }
    private boolean compatible(List<CashToken> a, List<CashToken> b) {
        return !a.isEmpty() && (b.isEmpty() || a.getFirst().denominationCents() == b.getFirst().denominationCents());
    }
    private boolean disjoint(List<CashToken> a, List<CashToken> b) {
        Set<UUID> serials = new HashSet<>(); a.forEach(token -> serials.add(token.serial()));
        for (var token : b) if (!serials.add(token.serial())) {
            bank.flag(token, "DUPLICATE", "Overlapping cash identities found while combining stacks"); return false;
        }
        return true;
    }
    private int capacity() { return bank.config().maximumBills(); }
    private static boolean ordinary(Inventory inventory) { return CashGuards.cashStorage(inventory); }

    /**
     * Raw slots a double-click may collect from. {@code InventoryView.countSlots()} adds the
     * Bukkit inventory sizes, which for the player's own view exceed the real menu (its
     * PlayerInventory also counts equipment the menu doesn't expose), so reading up to it
     * threw past the last slot. The own-inventory menu is result, 2x2 grid, armor, 27
     * storage and 9 hotbar slots (0..44); other menus are the top inventory plus 36.
     */
    static int collectableSlots(InventoryView view) {
        Inventory top = view.getTopInventory();
        if (top.getType() == InventoryType.CRAFTING) return 45;
        return top.getSize() + 36;
    }

    static boolean shiftsWithinPlayerInventory(InventoryClickEvent event) {
        return event.isShiftClick() && event.getView().getTopInventory().getType() == InventoryType.CRAFTING
                && event.getClickedInventory() instanceof PlayerInventory;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void click(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        ItemStack cursor = event.getCursor(), current = event.getCurrentItem();
        if (!CashItems.physical(cursor) && !CashItems.physical(current)) return;
        if (bank.blocked(player.getUniqueId())) { event.setCancelled(true); return; }
        if (event instanceof InventoryCreativeEvent) { event.setCancelled(true); return; }
        // Vanilla bundles split item counts without splitting the identity list. Keep these gestures closed.
        if (cursor != null && cursor.getItemMeta() instanceof BundleMeta
                || current != null && current.getItemMeta() instanceof BundleMeta) {
            event.setCancelled(true); bank.message(player, "restricted"); return;
        }
        List<CashToken> held = read(cursor), slot = read(current);
        if (CashItems.physical(cursor) && held.isEmpty() || CashItems.physical(current) && slot.isEmpty()) {
            event.setCancelled(true); bank.message(player, "invalid-cash"); return;
        }
        if (event.getRawSlot() < 0) {
            if (!held.isEmpty() && (event.isRightClick() || event.isLeftClick())) {
                event.setCancelled(true);
                drop(player, held, event.isRightClick() ? 1 : held.size(), player::setItemOnCursor);
            }
            return;
        }
        if (!ordinary(event.getClickedInventory())) return;
        if (event.getClick() == ClickType.DROP || event.getClick() == ClickType.CONTROL_DROP) {
            if (slot.isEmpty()) return;
            event.setCancelled(true);
            int count = event.getClick() == ClickType.DROP ? 1 : slot.size();
            drop(player, slot, count, event::setCurrentItem);
            return;
        }
        if (event.isShiftClick() && !slot.isEmpty()) {
            event.setCancelled(true);
            if (shiftsWithinPlayerInventory(event)) {
                List<CashToken> left = insert(player.getInventory(), slot, event.getSlot() < 9 ? 9 : 0, event.getSlot() < 9 ? 36 : 9);
                event.setCurrentItem(bank.stack(left)); return;
            }
            Inventory destination = event.getClickedInventory() == player.getInventory()
                    ? event.getView().getTopInventory() : player.getInventory();
            if (!ordinary(destination)) return;
            if (destination == player.getInventory() && event.getClickedInventory() == destination) return;
            // Match vanilla's quick-move order so the client's predicted slot is where the bills land.
            List<CashToken> left = destination instanceof PlayerInventory
                    ? insert(destination, slot, containerToPlayerOrder()) : insert(destination, slot);
            event.setCurrentItem(bank.stack(left)); return;
        }
        if (event.getClick() == ClickType.DOUBLE_CLICK && !held.isEmpty()) {
            event.setCancelled(true);
            // Plan every slot first and write afterwards: a failure part-way through must
            // never leave bills taken from slots but not yet on the cursor.
            List<CashToken> result = new ArrayList<>(held);
            Map<Integer, List<CashToken>> remainders = new LinkedHashMap<>();
            InventoryView view = event.getView();
            for (int raw = 0; raw < collectableSlots(view) && result.size() < capacity(); raw++) {
                if (!ordinary(view.getInventory(raw))) continue;
                ItemStack candidate = view.getItem(raw); List<CashToken> take = read(candidate);
                if (take.isEmpty() || !compatible(result, take) || !disjoint(result, take)) continue;
                int count = Math.min(capacity() - result.size(), take.size());
                result.addAll(take.subList(0, count)); remainders.put(raw, take.subList(count, take.size()));
            }
            remainders.forEach((raw, left) -> view.setItem(raw, bank.stack(left)));
            player.setItemOnCursor(bank.stack(result)); return;
        }
        if (event.getClick() != ClickType.LEFT && event.getClick() != ClickType.RIGHT) return;
        if (held.isEmpty() && !slot.isEmpty() && empty(cursor)) {
            event.setCancelled(true);
            int take = event.isRightClick() ? (slot.size() + 1) / 2 : slot.size();
            player.setItemOnCursor(bank.stack(slot.subList(0, take)));
            event.setCurrentItem(bank.stack(slot.subList(take, slot.size()))); return;
        }
        if (held.isEmpty() || !empty(current) && slot.isEmpty() || !compatible(held, slot)) return;
        event.setCancelled(true);
        if (!disjoint(held, slot)) return;
        int count = Math.min(event.isRightClick() ? 1 : held.size(), capacity() - slot.size());
        if (count <= 0 || !withinEnder(event.getClickedInventory(), held.getFirst().denominationCents() * count)) return;
        List<CashToken> result = new ArrayList<>(slot); result.addAll(held.subList(0, count));
        event.setCurrentItem(bank.stack(result)); player.setItemOnCursor(bank.stack(held.subList(count, held.size())));
    }

    private void drop(Player player, List<CashToken> tokens, int count, java.util.function.Consumer<ItemStack> source) {
        ItemStack original = bank.stack(tokens);
        ItemStack taken = bank.stack(tokens.subList(0, count));
        ItemStack remaining = bank.stack(tokens.subList(count, tokens.size()));
        source.accept(remaining);
        // Paper's arbitrary-stack overload throws forwards with the normal pickup delay.
        // It neither removes inventory items nor fires PlayerDropItemEvent itself.
        org.bukkit.entity.Item dropped = player.dropItem(taken);
        if (dropped == null || !dropped.isValid()) {
            source.accept(original);
            return;
        }
        PlayerDropItemEvent dropEvent = new PlayerDropItemEvent(player, dropped);
        plugin.getServer().getPluginManager().callEvent(dropEvent);
        if (dropEvent.isCancelled()) {
            dropped.remove();
            source.accept(original);
        }
    }

    /** Insert compatible claims first, then use free slots. Existing identities are never copied. */
    private List<CashToken> insert(Inventory inventory, List<CashToken> incoming) {
        int size = inventory instanceof PlayerInventory ? 36 : inventory.getSize();
        return insert(inventory, incoming, 0, size);
    }
    private List<CashToken> insert(Inventory inventory, List<CashToken> incoming, int start, int size) {
        int[] order = new int[Math.max(0, size - start)];
        for (int i = 0; i < order.length; i++) order[i] = start + i;
        return insert(inventory, incoming, order);
    }
    /**
     * Vanilla container menus quick-move into the player's slots in reverse menu order:
     * hotbar right to left, then main storage bottom-right to top-left.
     */
    static int[] containerToPlayerOrder() {
        int[] order = new int[36]; int index = 0;
        for (int slot = 8; slot >= 0; slot--) order[index++] = slot;
        for (int slot = 35; slot >= 9; slot--) order[index++] = slot;
        return order;
    }
    private List<CashToken> insert(Inventory inventory, List<CashToken> incoming, int[] order) {
        List<CashToken> left = new ArrayList<>(incoming);
        for (int pass = 0; pass < 2 && !left.isEmpty(); pass++) for (int i : order) {
            if (left.isEmpty()) break;
            ItemStack item = inventory.getItem(i); List<CashToken> existing = read(item);
            if (pass == 0 && existing.isEmpty() || pass == 1 && !empty(item)) continue;
            if (!compatible(left, existing) || !disjoint(left, existing)) continue;
            int count = Math.min(capacity() - existing.size(), left.size());
            while (count > 0 && !withinEnder(inventory, left.getFirst().denominationCents() * count)) count--;
            if (count <= 0 || !withinEnder(inventory, left.getFirst().denominationCents() * count)) continue;
            List<CashToken> result = new ArrayList<>(existing); result.addAll(left.subList(0, count));
            inventory.setItem(i, bank.stack(result)); left.subList(0, count).clear();
        }
        return List.copyOf(left);
    }
    private boolean withinEnder(Inventory inventory, long added) {
        if (inventory.getType() != InventoryType.ENDER_CHEST) return true;
        try {
            long total = added;
            for (var item : inventory.getContents()) total = Math.addExact(total, CashItems.value(item));
            return total <= bank.config().enderLimit();
        } catch (ArithmeticException invalid) { return false; }
    }

    /**
     * Multi-slot drags of cash are always cancelled. Paper restores the original
     * cursor after a cancelled drag (AbstractContainerMenu: DENY resets the carried
     * stack), so any split written into the slots during the event would leave the
     * full identity list on the cursor as well and duplicate every bill.
     *
     * <p>Physical bills still spread like vanilla: once the cancel has restored the
     * cursor, the next tick re-reads it and partitions its identities over the dragged
     * slots (right-drag one bill each, left-drag an even share), moving each bill from
     * the cursor to exactly one slot. Anything that changed in between aborts the spread.
     * A one-slot drag is sent by vanilla as an ordinary click.</p>
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void drag(InventoryDragEvent event) {
        if (!refusesDrag(event.getOldCursor())) return;
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player) || !CashItems.physical(event.getOldCursor())) return;
        if (event.getType() != DragType.SINGLE && event.getType() != DragType.EVEN) return;
        List<CashToken> held = read(event.getOldCursor()); if (held.isEmpty()) return;
        InventoryView view = event.getView();
        List<Integer> raws = event.getRawSlots().stream().sorted().toList();
        boolean single = event.getType() == DragType.SINGLE;
        Bukkit.getScheduler().runTask(plugin, () -> spread(player, view, held, raws, single));
    }
    static boolean refusesDrag(ItemStack oldCursor) { return CashItems.marked(oldCursor); }

    void spread(Player player, InventoryView view, List<CashToken> expected, List<Integer> raws, boolean single) {
        if (!player.isOnline() || player.getOpenInventory() != view || bank.blocked(player.getUniqueId())) return;
        List<CashToken> held = read(player.getItemOnCursor());
        if (!held.equals(expected)) return;
        // Plan every transfer before touching a slot: no return may happen once a bill has moved.
        List<Integer> targets = new ArrayList<>();
        Set<UUID> seen = new HashSet<>(); held.forEach(token -> seen.add(token.serial()));
        for (int raw : raws) {
            InventoryType.SlotType type = view.getSlotType(raw);
            if (type != InventoryType.SlotType.CONTAINER && type != InventoryType.SlotType.QUICKBAR) continue;
            if (!ordinary(view.getInventory(raw))) continue;
            ItemStack current = view.getItem(raw);
            if (empty(current)) { targets.add(raw); continue; }
            List<CashToken> existing = read(current);
            if (existing.isEmpty() || !compatible(held, existing) || existing.size() >= capacity()) continue;
            if (!disjoint(held, existing)) return;
            for (var token : existing) if (!seen.add(token.serial())) return;
            targets.add(raw);
        }
        int share = spreadShare(held.size(), targets.size(), single);
        if (share <= 0) return;
        List<CashToken> remaining = new ArrayList<>(held);
        for (int raw : targets) {
            if (remaining.isEmpty()) break;
            List<CashToken> existing = read(view.getItem(raw));
            Inventory inventory = view.getInventory(raw);
            int count = Math.min(share, Math.min(remaining.size(), capacity() - existing.size()));
            while (count > 0 && !withinEnder(inventory, remaining.getFirst().denominationCents() * count)) count--;
            if (count <= 0) continue;
            List<CashToken> result = new ArrayList<>(existing); result.addAll(remaining.subList(0, count));
            view.setItem(raw, bank.stack(result));
            remaining.subList(0, count).clear();
        }
        player.setItemOnCursor(bank.stack(remaining));
    }

    /** Bills per slot: right-drag places one each, left-drag splits evenly and keeps the remainder. */
    static int spreadShare(int bills, int slots, boolean single) {
        if (bills <= 0 || slots <= 0) return 0;
        return single ? 1 : bills / slots;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void drop(PlayerDropItemEvent event) {
        ItemStack dropped = event.getItemDrop().getItemStack();
        if (!CashItems.physical(dropped)) return;
        var claims = CashItems.claims(dropped);
        if (claims.isEmpty()) { event.setCancelled(true); return; }
        if (CashItems.validAmount(dropped, claims.get())) return;
        ItemStack remaining = event.getPlayer().getInventory().getItemInMainHand();
        if (!CashItems.claims(remaining).equals(claims) || dropped.getAmount() + remaining.getAmount() != claims.get().size()) {
            event.setCancelled(true); return;
        }
        int count = dropped.getAmount();
        event.getPlayer().getInventory().setItemInMainHand(bank.stack(claims.get().subList(count, claims.get().size())));
        event.getItemDrop().setItemStack(bank.stack(claims.get().subList(0, count)));
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void pickup(EntityPickupItemEvent event) {
        if (!CashItems.physical(event.getItem().getItemStack())) return;
        event.setCancelled(true);
        if (!(event.getEntity() instanceof Player player) || bank.blocked(player.getUniqueId())) return;
        List<CashToken> tokens = read(event.getItem().getItemStack()); if (tokens.isEmpty()) return;
        List<CashToken> left = insert(player.getInventory(), tokens);
        int taken = tokens.size() - left.size();
        // The vanilla pickup is cancelled so bills can be merged by identity; send the
        // ordinary pickup animation (and its client-side sound) for what was taken.
        if (taken > 0) player.playPickupItemAnimation(event.getItem(), taken);
        if (left.isEmpty()) event.getItem().remove(); else event.getItem().setItemStack(bank.stack(left));
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void hopperPickup(InventoryPickupItemEvent event) {
        if (!CashItems.physical(event.getItem().getItemStack())) return;
        event.setCancelled(true);
        if (!ordinary(event.getInventory())) return;
        List<CashToken> tokens = read(event.getItem().getItemStack()); if (tokens.isEmpty()) return;
        List<CashToken> left = insert(event.getInventory(), tokens);
        if (left.isEmpty()) event.getItem().remove(); else event.getItem().setItemStack(bank.stack(left));
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void hopper(InventoryMoveItemEvent event) {
        if (!CashItems.physical(event.getItem())) return;
        event.setCancelled(true);
        if (!ordinary(event.getSource()) || !ordinary(event.getDestination())) return;
        var identity = CashItems.claims(event.getItem()); if (identity.isEmpty()) return;
        Bukkit.getScheduler().runTask(plugin, () -> {
            for (int slot = 0; slot < event.getSource().getSize(); slot++) {
                List<CashToken> current = read(event.getSource().getItem(slot));
                if (!current.equals(identity.get())) continue;
                List<CashToken> left = insert(event.getDestination(), current.subList(0, 1));
                if (left.isEmpty()) event.getSource().setItem(slot, bank.stack(current.subList(1, current.size())));
                return;
            }
        });
    }
}
