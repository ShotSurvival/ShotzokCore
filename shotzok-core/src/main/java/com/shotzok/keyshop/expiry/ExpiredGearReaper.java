package com.shotzok.keyshop.expiry;

import com.shotzok.keyshop.provenance.KeyShopProvenanceService;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.ItemContainerContents;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.block.DoubleChest;
import org.bukkit.block.ShulkerBox;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.inventory.BlockInventoryHolder;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * Destroys timed Keyshop gear once its purchase expiry has passed, lazily,
 * wherever the item is next actually looked at.
 *
 * <p>The online sweep never accesses offline playerdata or unopened containers.
 * An expired item sitting in a chest in an unloaded chunk simply stays there
 * until something reads it, which is indistinguishable from being gone as far
 * as any player can tell, and avoids a scheduled job that would have to walk
 * every world and every offline profile to find a handful of items.
 *
 * <p>Every decision here goes through the signature-verifying provenance
 * service. A player-crafted item with a lapsed-looking expiry tag but no valid
 * signature is left completely alone - this destroys items, so it must only
 * ever fire on gear this server provably issued.
 */
public final class ExpiredGearReaper implements Listener {
    private final KeyShopProvenanceService provenance;
    private final ExpiredGearNotifier notifier;
    private final LongSupplier clock;
    private final Predicate<HumanEntity> playerBlocked;
    private final Predicate<Inventory> inventoryBlocked;

    public ExpiredGearReaper(KeyShopProvenanceService provenance) {
        this(provenance, ExpiredGearNotifier.SILENT);
    }

    public ExpiredGearReaper(
            KeyShopProvenanceService provenance,
            ExpiredGearNotifier notifier
    ) {
        this(provenance, notifier, System::currentTimeMillis);
    }

    ExpiredGearReaper(
            KeyShopProvenanceService provenance,
            ExpiredGearNotifier notifier,
            LongSupplier clock
    ) {
        this(provenance, notifier, clock, player -> false, inventory -> false);
    }

    public ExpiredGearReaper(
            KeyShopProvenanceService provenance,
            ExpiredGearNotifier notifier,
            Predicate<HumanEntity> playerBlocked,
            Predicate<Inventory> inventoryBlocked
    ) {
        this(provenance, notifier, System::currentTimeMillis, playerBlocked, inventoryBlocked);
    }

    ExpiredGearReaper(
            KeyShopProvenanceService provenance,
            ExpiredGearNotifier notifier,
            LongSupplier clock,
            Predicate<HumanEntity> playerBlocked,
            Predicate<Inventory> inventoryBlocked
    ) {
        this.provenance = provenance;
        this.notifier = Objects.requireNonNull(notifier, "notifier");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.playerBlocked = Objects.requireNonNull(playerBlocked, "playerBlocked");
        this.inventoryBlocked = Objects.requireNonNull(inventoryBlocked, "inventoryBlocked");
    }

    private boolean blocked(HumanEntity player) {
        try {
            return playerBlocked.test(player);
        } catch (RuntimeException | LinkageError exception) {
            return true;
        }
    }

    private boolean blocked(Inventory inventory) {
        try {
            return inventoryBlocked.test(inventory)
                    || inventory.getHolder(false) instanceof HumanEntity owner && blocked(owner);
        } catch (RuntimeException | LinkageError exception) {
            return true;
        }
    }

    /**
     * Whether this stack is provably issued gear that has run out, by either
     * of the two limits a product can carry - its purchase expiry or its block
     * budget.
     */
    public boolean expired(ItemStack stack) {
        if (provenance == null
                || stack == null
                || stack.getType().isAir()
                || stack.getAmount() <= 0) {
            return false;
        }
        try {
            return provenance.spent(stack, clock.getAsLong());
        } catch (RuntimeException | LinkageError exception) {
            // An unreadable item is never destroyed on a guess.
            return false;
        }
    }

    /**
     * Which limit finished this stack off, for the message the player gets.
     *
     * <p>Derived from the item rather than threaded through every removal
     * path: the stack is still in hand at the point it is announced, and one
     * extra read there is cheaper than carrying a reason through the sweep.
     */
    private ExpiredGearNotifier.Reason reason(ItemStack stack) {
        try {
            java.util.OptionalInt budget = provenance.blockBudget(stack);
            if (budget != null
                    && budget.isPresent()
                    && provenance.blocksUsed(stack) >= budget.getAsInt()) {
                return ExpiredGearNotifier.Reason.BLOCKS;
            }
        } catch (RuntimeException | LinkageError exception) {
            // Falls through to the time wording, which is the older of the two.
        }
        return ExpiredGearNotifier.Reason.TIME;
    }

    /**
     * Clears every expired stack from an inventory.
     *
     * @return how many slots were emptied
     */
    public int sweep(Inventory inventory) {
        return removeExpired(inventory).size();
    }

    /** Clears every expired stack and tells the player what it destroyed. */
    public int sweep(Inventory inventory, Player recipient) {
        List<ItemStack> destroyed = removeExpired(inventory);
        announce(recipient, destroyed);
        return destroyed.size();
    }

    /**
     * Sweeps every authoritative item location currently owned or viewed by
     * one online player.
     *
     * <p>This is the periodic counterpart to the event hooks. The packet-only
     * countdown can reach {@code 0s} without causing an inventory event, so an
     * online player must not be able to keep expired gear indefinitely simply
     * by standing still. Plugin-menu icons remain excluded by
     * {@link #storesRealItems(Inventory)}.
     */
    public int sweepOnlinePlayer(Player player) {
        if (provenance == null || player == null || blocked(player)) {
            return 0;
        }
        List<ItemStack> destroyed = new ArrayList<>();
        try {
            destroyed.addAll(removeExpired(player.getInventory()));
        } catch (RuntimeException | LinkageError exception) {
            // Continue with the other independently readable locations.
        }
        Inventory enderChest = null;
        try {
            enderChest = player.getEnderChest();
            destroyed.addAll(removeExpired(enderChest));
        } catch (RuntimeException | LinkageError exception) {
            // An unreadable ender chest is left unchanged.
        }
        try {
            destroyed.addAll(removeExpiredFromCursor(player));
        } catch (RuntimeException | LinkageError exception) {
            // An unreadable cursor is never destroyed on a guess.
        }
        try {
            InventoryView view = player.getOpenInventory();
            Inventory top = view == null ? null : view.getTopInventory();
            if (top != enderChest && storesRealItems(top)) {
                destroyed.addAll(removeExpired(top));
            }
        } catch (RuntimeException | LinkageError exception) {
            // A disappearing view must not stop future scheduled sweeps.
        }
        announce(player, destroyed);
        return destroyed.size();
    }

    /**
     * Removes every expired stack and returns exactly what was destroyed, so a
     * caller can report it before the stacks are gone for good.
     */
    public List<ItemStack> removeExpired(Inventory inventory) {
        if (provenance == null || inventory == null || blocked(inventory)) {
            return List.of();
        }
        ItemStack[] contents;
        try {
            contents = inventory.getContents();
        } catch (RuntimeException exception) {
            return List.of();
        }
        List<ItemStack> destroyed = new ArrayList<>();
        for (int slot = 0; slot < contents.length; slot++) {
            if (expired(contents[slot])) {
                inventory.setItem(slot, null);
                destroyed.add(contents[slot]);
                continue;
            }
            ShulkerSweep shulker = removeExpiredFromShulker(contents[slot]);
            if (shulker != null && !shulker.destroyed().isEmpty()) {
                inventory.setItem(slot, shulker.replacement());
                destroyed.addAll(shulker.destroyed());
            }
        }
        return destroyed;
    }

    private List<ItemStack> removeExpiredFromCursor(HumanEntity player) {
        ItemStack cursor = player.getItemOnCursor();
        if (expired(cursor)) {
            player.setItemOnCursor(null);
            return List.of(cursor);
        }
        ShulkerSweep shulker = removeExpiredFromShulker(cursor);
        if (shulker != null) {
            player.setItemOnCursor(shulker.replacement());
            return shulker.destroyed();
        }
        return List.of();
    }

    /**
     * Builds a replacement shulker with only provably spent contents removed.
     * The source item is never mutated: if any block-state operation fails,
     * the caller receives no result and leaves the whole shulker untouched.
     */
    private ShulkerSweep removeExpiredFromShulker(ItemStack source) {
        try {
            if (source == null
                    || source.getAmount() != 1
                    || !source.getType().name().endsWith("SHULKER_BOX")
                    || !holdsSpentGear(source)) {
                return null;
            }
            ItemStack replacement = source.clone();
            if (!(replacement.getItemMeta() instanceof BlockStateMeta meta)
                    || !(meta.getBlockState() instanceof ShulkerBox shulker)) {
                return null;
            }
            ItemStack[] stored = shulker.getInventory().getStorageContents();
            ItemStack[] retained = java.util.Arrays.copyOf(stored, stored.length);
            List<ItemStack> destroyed = new ArrayList<>();
            for (int slot = 0; slot < retained.length; slot++) {
                if (expired(retained[slot])) {
                    destroyed.add(retained[slot]);
                    retained[slot] = null;
                }
            }
            if (destroyed.isEmpty()) {
                return null;
            }
            shulker.getInventory().setStorageContents(retained);
            meta.setBlockState(shulker);
            if (!replacement.setItemMeta(meta)) {
                return null;
            }
            return new ShulkerSweep(replacement, List.copyOf(destroyed));
        } catch (RuntimeException | LinkageError exception) {
            return null;
        }
    }

    /**
     * Read-only pre-check of a shulker's stored items, straight from its
     * container component.
     *
     * <p>The rewrite above clones the shulker and builds its block state, which
     * the periodic sweep used to pay every second for every shulker a player
     * carries, holds in the ender chest or has open. Nearly all of them hold
     * nothing spent, so the same {@link #expired(ItemStack)} test runs over the
     * component first and the rewrite only happens when it finds something. It
     * is the same decision on the same stored items, and the rewrite still
     * re-decides every slot on the stacks it actually writes, so nothing is
     * removed on the strength of this check alone.
     */
    private boolean holdsSpentGear(ItemStack shulker) {
        ItemContainerContents stored = shulker.getData(DataComponentTypes.CONTAINER);
        if (stored == null) {
            return false;
        }
        for (ItemStack item : stored.contents()) {
            if (expired(item)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Reports destroyed gear, once per distinct item.
     *
     * <p>A player who had the same expired gear in several slots gets one line,
     * not one per stack: the point is to explain where an item went, and
     * repeating it just buries the explanation.
     */
    public void announce(Player recipient, Collection<ItemStack> destroyed) {
        if (recipient == null || destroyed == null || destroyed.isEmpty()) {
            return;
        }
        Set<String> reported = new LinkedHashSet<>();
        for (ItemStack stack : destroyed) {
            if (stack != null && reported.add(identity(stack))) {
                announce(recipient, stack);
            }
        }
    }

    /** Reports one destroyed stack. */
    public void announce(Player recipient, ItemStack destroyed) {
        if (recipient == null || destroyed == null) {
            return;
        }
        try {
            notifier.notifyExpired(recipient, destroyed, reason(destroyed));
        } catch (RuntimeException | LinkageError exception) {
            // Feedback must never be able to undo or interrupt the removal.
        }
    }

    private String identity(ItemStack stack) {
        try {
            ItemMeta meta = stack.getItemMeta();
            if (meta != null && meta.hasDisplayName() && meta.displayName() != null) {
                return PlainTextComponentSerializer.plainText()
                        .serialize(meta.displayName());
            }
        } catch (RuntimeException | LinkageError exception) {
            // Falls through to the material, which is always available.
        }
        return stack.getType().name();
    }

    /**
     * Covers the ender chest and ordinary storage, plus the player's own
     * inventory, on every open. This is the widest net that costs nothing: the
     * expiry tag is a plain persistent-data read, so only a stack that already
     * claims to have run out ever pays for a signature check.
     */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onInventoryOpen(InventoryOpenEvent event) {
        if (provenance == null) {
            return;
        }
        HumanEntity opener = event.getPlayer();
        if (blocked(opener)) {
            return;
        }
        List<ItemStack> destroyed =
                new ArrayList<>(removeExpired(opener.getInventory()));
        Inventory top = event.getInventory();
        if (storesRealItems(top)) {
            destroyed.addAll(removeExpired(top));
        }
        // Announced once across both, so gear in the chest and a copy in the
        // player's own inventory do not produce two identical lines.
        if (opener instanceof Player player) {
            announce(player, destroyed);
        }
    }

    /**
     * Charges the swing against the tool's block budget, then destroys the
     * tool if that was the last of it.
     *
     * <p>Also the reason an expired tool cannot outlive its timer: a player
     * who is online and mining continuously never touches any of the other
     * checks, so without this an expired tool would keep working until they
     * happened to open an inventory. The break itself is left alone;
     * cancelling it would look like a broken tool rather than a spent one.
     *
     * <p>Runs after the break is final - MONITOR, cancelled events skipped -
     * so a swing that another plugin vetoed never costs the player a block.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        if (provenance == null || blocked(event.getPlayer())) {
            return;
        }
        chargeBlockAndDestroyIfSpent(event.getPlayer());
    }

    /**
     * Refuses the break while an economy transfer holds the player's inventory
     * and the tool in hand is limited gear.
     *
     * <p>The MONITOR charge above must not write to the inventory during such a
     * hold - a bank recovery or an uncertain auction delivery is proving its
     * own snapshot of that inventory - so it skips the player. Letting the
     * break go through anyway would let a budgeted tool mine for free and a
     * timed one keep working past its expiry for as long as the hold lasts.
     * Cancelling the break is the fail-closed answer: it touches no item,
     * charges nothing, destroys nothing, and the tool works normally again the
     * moment the hold is released.
     *
     * <p>Only gear this server provably issued with a limit is refused. A
     * stack that merely carries a budget or expiry tag without a valid
     * signature is not honoured as limited gear, so it is not refused either;
     * a verification that itself fails refuses the break, never the item.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void refuseLimitedGearWhileBlocked(BlockBreakEvent event) {
        if (provenance == null || !blocked(event.getPlayer())) {
            return;
        }
        ItemStack held;
        try {
            held = event.getPlayer().getInventory().getItemInMainHand();
        } catch (RuntimeException | LinkageError exception) {
            return;
        }
        if (limitedGear(held)) {
            event.setCancelled(true);
        }
    }

    /**
     * Whether this stack is signed Keyshop gear carrying an expiry or a block
     * budget. The unsigned tag check runs first so ordinary tools never pay
     * for a signature verification.
     */
    boolean limitedGear(ItemStack stack) {
        if (provenance == null
                || stack == null
                || stack.getType().isAir()
                || stack.getAmount() <= 0
                || !KeyShopProvenanceService.carriesProvenanceTags(stack)) {
            return false;
        }
        try {
            return provenance.blockBudget(stack).isPresent()
                    || provenance.expiresAt(stack).isPresent();
        } catch (RuntimeException | LinkageError exception) {
            // Cannot tell whether the limit applies: refuse this one break
            // rather than let a possibly limited tool work for free.
            return true;
        }
    }

    /**
     * Adds this block to the held tool's tally, if it has one.
     *
     * <p>Nothing happens at all for a tool with no block budget, which is
     * every tool on the server but one: the check is a single persistent-data
     * read and costs no signature verification. The mutated stack is written
     * back explicitly rather than relying on the main-hand accessor handing
     * out a live reference - a tally that silently failed to persist would
     * make the budget infinite, which is the one failure mode here that a
     * player would never report.
     */
    private void chargeBlockAndDestroyIfSpent(Player player) {
        PlayerInventory inventory = player.getInventory();
        ItemStack held = inventory.getItemInMainHand();
        if (held == null || held.getType().isAir() || held.getAmount() <= 0) {
            return;
        }
        try {
            if (provenance.recordBlockBroken(held) > 0) {
                inventory.setItemInMainHand(held);
            }
        } catch (RuntimeException | LinkageError exception) {
            // A tool whose tally cannot be written simply keeps working; this
            // must never break the mining loop it runs inside.
        }

        /*
         * Check the exact stack that was charged. Re-reading the main hand
         * here is unsafe: inventory implementations may hand back a stale
         * copy immediately after setItemInMainHand, making the last charged
         * block display zero while the tool survives it.
         */
        if (expired(held)) {
            inventory.setItemInMainHand(null);
            announce(player, held);
        }
    }

    /** Catches gear the moment a player selects it on the hotbar. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onItemHeld(PlayerItemHeldEvent event) {
        if (provenance == null || blocked(event.getPlayer())) {
            return;
        }
        Player player = event.getPlayer();
        ItemStack selected = player.getInventory().getItem(event.getNewSlot());
        if (expired(selected)) {
            player.getInventory().setItem(event.getNewSlot(), null);
            announce(player, selected);
        }
    }

    /**
     * Whether an opened window holds stored items rather than GUI decoration.
     *
     * <p>Tested by holder rather than by {@link InventoryType}, because a
     * plugin menu built with {@code createInventory} reports type
     * {@code CHEST} and is indistinguishable from a real chest that way. Only
     * block/entity storage or the player's own ender chest is swept; every plugin
     * menu, ours included, keeps control of its own icons.
     */
    static boolean storesRealItems(Inventory inventory) {
        if (inventory == null) {
            return false;
        }
        InventoryHolder holder;
        try {
            holder = inventory.getHolder(false);
        } catch (RuntimeException exception) {
            return false;
        }
        if (holder instanceof BlockInventoryHolder || holder instanceof DoubleChest
                || holder instanceof org.bukkit.entity.ChestBoat
                || holder instanceof org.bukkit.entity.minecart.StorageMinecart
                || holder instanceof org.bukkit.entity.minecart.HopperMinecart
                || holder instanceof org.bukkit.entity.AbstractHorse) {
            return true;
        }
        return inventory.getType() == InventoryType.ENDER_CHEST
                && holder instanceof HumanEntity;
    }

    /**
     * Catches the item a player is actually touching, so gear cannot be moved,
     * swapped or picked up in the moment after it runs out.
     *
     * <p>Only the slots involved in this one click are examined; sweeping the
     * whole view on every click would be wasted work when the open handler has
     * already cleared it.
     *
     * <p>Clicks inside a plugin menu are ignored for the same reason the open
     * sweep skips them. Those icons are display clones the menu owns, and
     * blanking one - then cancelling the click that was about to be handled -
     * would break the menu rather than destroy anything real.
     */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onInventoryClick(InventoryClickEvent event) {
        if (provenance == null || !holdsRealItems(event.getClickedInventory())
                || blocked(event.getWhoClicked()) || blocked(event.getClickedInventory())
                || blocked(event.getView().getTopInventory())) {
            return;
        }
        List<ItemStack> destroyed = new ArrayList<>();
        ItemStack clicked = event.getCurrentItem();
        if (expired(clicked)) {
            event.setCurrentItem(null);
            destroyed.add(clicked);
        }
        HumanEntity clicker = event.getWhoClicked();
        ItemStack carried = event.getCursor();
        if (expired(carried)) {
            clicker.setItemOnCursor(null);
            destroyed.add(carried);
        }
        int hotbarButton = event.getHotbarButton();
        if (hotbarButton >= 0) {
            // The swap target is always a slot of the player's own inventory.
            ItemStack swapped = clicker.getInventory().getItem(hotbarButton);
            if (expired(swapped)) {
                clicker.getInventory().setItem(hotbarButton, null);
                destroyed.add(swapped);
            }
        }
        if (!destroyed.isEmpty()) {
            // The click referred to an item that no longer exists, so letting
            // vanilla resolve it would move or duplicate a stale stack.
            event.setCancelled(true);
            if (clicker instanceof Player player) {
                announce(player, destroyed);
            }
        }
    }

    /** The player's own inventory, or a container that stores real items. */
    static boolean holdsRealItems(Inventory inventory) {
        return inventory != null
                && (inventory.getType() == InventoryType.PLAYER
                || storesRealItems(inventory));
    }

    private record ShulkerSweep(
            ItemStack replacement,
            List<ItemStack> destroyed
    ) {
    }
}
