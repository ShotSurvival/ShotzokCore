package com.shotzok.economy.sell;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.money.ShotzokMoneyModule;
import com.shotzok.keyshop.provenance.KeyShopProvenanceService;
import java.nio.file.Path;
import java.util.*;
import java.util.logging.Level;
import org.bukkit.*;
import org.bukkit.block.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.inventory.*;
import org.bukkit.event.world.*;
import org.bukkit.inventory.*;
import org.bukkit.persistence.PersistentDataType;

/** Chest source adapter for the normal, idempotent Sell settlement. Main-thread world mutations only. */
final class SellAxeListener implements Listener {
    static final String PRODUCT_ID = "sell_axe";
    private final ShotzokCorePlugin plugin;
    private final ShotzokSellModule sell;
    private final ShotzokMoneyModule money;
    private final KeyShopProvenanceService provenance;
    private final SellEligibilityPolicy eligibility;
    private final SellShulkerTransfer shulkers;
    private final NamespacedKey proofKey = NamespacedKey.fromString(ChestSaveVerifier.KEY);
    private final Map<ChestSalePlan.Position, Work> locked = new HashMap<>();
    private final ChestChunkSaver chunkSaver;
    private boolean loaded;
    private boolean journalAbandoned;
    private boolean stopped;

    SellAxeListener(ShotzokCorePlugin plugin, ShotzokSellModule sell, ShotzokMoneyModule money,
                    KeyShopProvenanceService provenance, SellShulkerTransfer shulkers) {
        this.plugin = plugin; this.sell = sell; this.money = money;
        this.provenance = provenance; this.shulkers = shulkers;
        eligibility = new SellEligibilityPolicy(provenance);
        chunkSaver = ChestChunkSaver.create(plugin.getLogger());
    }

    void enable() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        later(this::load, 1);
    }

    void disable() { stopped = true; HandlerList.unregisterAll(this); }

    private SellPersistenceService store() { return money.sellPersistence().orElseThrow(); }

    /*
     * Until the journal has been read every chest is guarded, because any of
     * them could be a pending source. That window must end: while Money is
     * merely starting it is retried, but once Money is terminally unavailable
     * the journal cannot be read in this process at all, and guarding every
     * chest on the server until a restart froze all storage. The per-journal
     * guard is not needed for safety then - no sale can prepare, pay or
     * release without Money, and recovery on the next healthy start refuses
     * any half that is not exactly one of its snapshots (and a post-sale half
     * that lacks this sale's own proof), so tampering can only hold a sale,
     * never pay for items still in the chest.
     */
    private void load() {
        if (sell.moneyTerminallyUnavailable()) { abandonJournalRead(); return; }
        if (money.sellPersistence().isEmpty()) { later(this::load, 20); return; }
        store().pendingChestSales().whenComplete((pending, failure) -> main(() -> {
            if (failure != null || pending == null) {
                if (sell.moneyTerminallyUnavailable()) abandonJournalRead();
                else later(this::load, 20);
                return;
            }
            List<Work> recoverable = lockJournals(pending);
            loaded = true;
            recoverable.forEach(this::recover);
        }));
    }

    private void abandonJournalRead() {
        if (journalAbandoned) return;
        journalAbandoned = true;
        plugin.getLogger().severe("Sell Axe chest journals could not be read because Money is unavailable."
                + " Chests are no longer globally guarded and Sell Axe sales are refused until Money is"
                + " repaired and the server restarts; pending chest sales are re-verified against their"
                + " snapshots then.");
    }

    /**
     * Locks every journaled position and returns the journals that may run
     * recovery. A journal that cannot be decoded, or overlaps another, locks
     * only its own positions and is never recovered automatically; the rest
     * of the server is unaffected.
     */
    List<Work> lockJournals(Map<UUID, byte[]> pending) {
        Map<UUID, Work> works = new LinkedHashMap<>();
        for (var entry : pending.entrySet()) {
            try {
                ChestSalePlan plan = ChestSalePlan.decode(entry.getValue());
                Work work = new Work(plan.positions, null, new HashSet<>());
                work.id = entry.getKey(); work.plan = plan;
                works.put(entry.getKey(), work);
            } catch (RuntimeException | LinkageError undecodable) {
                List<ChestSalePlan.Position> positions;
                try { positions = ChestSalePlan.decodePositions(entry.getValue()); }
                catch (RuntimeException | LinkageError unreadable) { positions = List.of(); }
                plugin.getLogger().log(Level.SEVERE, "Sell Axe journal " + entry.getKey()
                        + " cannot be decoded; " + (positions.isEmpty()
                        ? "its positions are unknown and cannot be guarded"
                        : "only its own chest " + positions + " stays guarded")
                        + " until an operator reconciles it.", undecodable);
                Work held = new Work(positions, null, new HashSet<>());
                held.id = entry.getKey();
                positions.forEach(p -> locked.putIfAbsent(p, held));
            }
        }
        Set<UUID> overlapping = new HashSet<>();
        for (Work work : works.values()) {
            for (var position : work.positions) {
                Work previous = locked.putIfAbsent(position, work);
                if (previous != null && previous != work) {
                    overlapping.add(work.id);
                    if (previous.id != null) overlapping.add(previous.id);
                }
            }
        }
        List<Work> recoverable = new ArrayList<>();
        for (Work work : works.values()) {
            if (overlapping.contains(work.id)) {
                plugin.getLogger().severe("Sell Axe journal " + work.id + " overlaps another pending chest"
                        + " journal at " + work.positions + "; it stays guarded and is not recovered.");
            } else {
                recoverable.add(work);
            }
        }
        return recoverable;
    }

    static boolean usable(ItemStack item, KeyShopProvenanceService provenance) {
        return authentic(item, provenance) && !provenance.spent(item, System.currentTimeMillis());
    }

    private static boolean authentic(ItemStack item, KeyShopProvenanceService provenance) {
        return provenance != null && item != null && item.getType().name().endsWith("_AXE")
                && provenance.verify(item, PRODUCT_ID) && provenance.verifyCurrent(item);
    }

    // Respect protection plugins' break vetoes, then replace the actual break with a sale.
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void mine(BlockBreakEvent event) {
        Player player = event.getPlayer();
        ItemStack held = player.getInventory().getItemInMainHand();
        if (event.isCancelled() || !(event.getBlock().getState() instanceof Chest chest)
                || !authentic(held, provenance)) return;
        event.setCancelled(true);
        event.setDropItems(false);
        event.setExpToDrop(0);
        // The timer can finish between online sweeps. Still protect the chest;
        // the next safe sweep removes the axe, without starting another sale.
        if (provenance.spent(held, System.currentTimeMillis())) return;
        if (!loaded || sell.moneyTerminallyUnavailable() || !player.isOnline() || !player.hasPermission(ShotzokSellModule.USE_PERMISSION)
                || player.getGameMode() != GameMode.SURVIVAL && player.getGameMode() != GameMode.ADVENTURE
                || plugin.hasEventInventory(player.getUniqueId())
                || plugin.hasEconomyInventoryTransfer(player.getUniqueId())) return;
        Inventory inventory = chest.getInventory();
        List<ChestSalePlan.Position> positions = positions(inventory);
        if (positions.isEmpty() || positions.stream().anyMatch(locked::containsKey)
                || !inventory.getViewers().isEmpty()) {
            sell.chestFeedback(player, "busy", 0); return;
        }
        Work work = new Work(positions, player.getUniqueId(), new HashSet<>());
        positions.forEach(p -> locked.put(p, work));
        next(work);
    }

    private void next(Work work) {
        try {
            ItemStack[] before = ChestSalePlan.capture(work.positions);
            SellPriceSnapshot prices = sell.priceSnapshot();
            var batch = ChestSaleSelection.select(before, prices, eligibility, shulkers, provenance, work.retainedShells);
            if (batch.sold().isEmpty()) { finish(work, true); return; }
            SellPreparedSale sale = new SellPreparedSale(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                    work.player, prices.fingerprint(), batch.sold());
            work.id = sale.saleId();
            work.plan = new ChestSalePlan(work.positions, before, batch.after());
            store().prepareChest(sale, work.plan.encode()).whenComplete((result, failure) -> main(() -> {
                if (failure != null || result == null || result.status() == SellStorageStatus.COMMIT_OUTCOME_UNKNOWN) {
                    hold(work, "Chest preparation outcome is unknown", failure); return;
                }
                if (!result.accepted()) { finish(work, false); return; }
                recover(work);
            }));
        } catch (RuntimeException | LinkageError failure) {
            if (work.id == null) finish(work, false);
            else hold(work, "Chest preparation failed", failure);
        }
    }

    private void recover(Work work) {
        store().sale(work.id).whenComplete((record, failure) -> main(() -> {
            if (failure != null || record == null || record.isEmpty()) {
                hold(work, "Chest sale record unavailable", failure); return;
            }
            SellSagaSnapshot saga = record.get();
            if (work.player == null) work.player = saga.playerId();
            work.saga = saga;
            if (saga.state() == SellSagaState.MANUAL_HOLD) { hold(work, "Chest sale needs manual recovery", null); return; }
            boolean returning = saga.state() == SellSagaState.RETURN_PENDING || saga.state() == SellSagaState.RETURNED
                    || saga.state() == SellSagaState.CANCELLED;
            try {
                if (!work.plan.matchesRecoverableHalves()) {
                    hold(work, "Chest differs from both journaled snapshots", null); return;
                }
                if (saga.state() == SellSagaState.PREPARED && !postHalvesProven(work)) {
                    hold(work, "Chest shows its post-sale contents without this sale's proof", null); return;
                }
                applyAndVerify(work, returning, () -> {
                    if (returning) {
                        if (saga.state() == SellSagaState.RETURN_PENDING) transition(work, SellSagaState.RETURNED, () -> release(work, false));
                        else release(work, false);
                    } else if (saga.state() == SellSagaState.COMPLETED) release(work, true);
                    else if (saga.state() == SellSagaState.PREPARED) transition(work, SellSagaState.ESCROWED, () -> settle(work));
                    else settle(work);
                });
            } catch (RuntimeException | LinkageError error) { hold(work, "Chest recovery failed", error); }
        }));
    }

    private void applyAndVerify(Work work, boolean returning, Runnable continuation) {
        String proof = proof(work, returning);
        ItemStack[] contents = returning ? work.plan.before : work.plan.after;
        List<ChestSaveVerifier.Target> targets = new ArrayList<>();
        for (int half = 0; half < work.positions.size(); half++) {
            var p = work.positions.get(half);
            Chest chest = p.chest();
            plugin.chunkTickets().retain(chest.getWorld(), p.x() >> 4, p.z() >> 4, work);
            for (var viewer : List.copyOf(chest.getInventory().getViewers())) viewer.closeInventory();
            chest.getBlockInventory().setStorageContents(ChestSalePlan.cloneItems(Arrays.copyOfRange(contents, half * 27, half * 27 + 27)));
            Chest updated = p.chest();
            updated.getPersistentDataContainer().set(proofKey, PersistentDataType.STRING, proof);
            if (!updated.update(false, false)) throw new IllegalStateException("Chest proof update failed");
            Path region = ChestSaveVerifier.regionDirectory(updated.getWorld().getWorldFolder().toPath(),
                    updated.getWorld().getEnvironment(), updated.getWorld().getKey())
                    .resolve("r." + (p.x() >> 9) + "." + (p.z() >> 9) + ".mca");
            targets.add(new ChestSaveVerifier.Target(region, p.x(), p.y(), p.z()));
        }
        // Deliberately once per batch, not once per mined chest: each batch is
        // its own sale whose POST proof must be durable before that batch is
        // paid (or its RETURNED proof before release). Only the chest's own
        // chunk(s) are saved (the same per-chunk save World#save runs for
        // every loaded chunk); the write is asynchronous and the verifier
        // fsyncs only the one region file it reads, off the main thread.
        chunkSaver.save(work.positions.getFirst().chest().getWorld(), ChestChunkSaver.chunks(work.positions));
        verify(work, targets, proof, continuation, 0);
    }

    private static String proof(Work work, boolean returning) {
        return work.id + ":" + (returning ? "RETURNED" : "POST") + ":"
                + HexFormat.of().formatHex(SellPayloadCodec.sha256(work.plan.encode()));
    }

    /*
     * A PREPARED sale has not proven its post-sale state yet, so a half that
     * already shows those contents is legitimate only if this plugin wrote it:
     * the contents and the POST proof are set in the same tick and therefore
     * reach the region file together. A half that merely looks like the post
     * state (someone removed exactly the sold items while the chest was not
     * guarded) would otherwise be paid for while the player kept the items.
     */
    private boolean postHalvesProven(Work work) {
        ItemStack[] current = ChestSalePlan.capture(work.positions);
        String expected = proof(work, false);
        for (int half = 0; half < work.positions.size(); half++) {
            ItemStack[] contents = Arrays.copyOfRange(current, half * 27, half * 27 + 27);
            if (Arrays.equals(contents, Arrays.copyOfRange(work.plan.before, half * 27, half * 27 + 27))) continue;
            String present = work.positions.get(half).chest().getPersistentDataContainer()
                    .get(proofKey, PersistentDataType.STRING);
            if (!expected.equals(present)) return false;
        }
        return true;
    }

    private void verify(Work work, List<ChestSaveVerifier.Target> targets, String proof, Runnable continuation, int attempt) {
        plugin.getServer().getScheduler().runTaskAsynchronously(plugin, () -> {
            boolean valid = true;
            try { for (var target : targets) valid &= ChestSaveVerifier.verify(target, proof); }
            catch (Exception failure) { valid = false; }
            boolean verified = valid;
            main(() -> {
                if (verified) continuation.run();
                else if (attempt < 100) later(() -> verify(work, targets, proof, continuation, attempt + 1), 2);
                else hold(work, "Chest chunk save could not be verified; no unproven payment or release", null);
            });
        });
    }

    private void transition(Work work, SellSagaState target, Runnable continuation) {
        store().transition(work.id, work.saga.state(), target,
                SellPayloadCodec.recoveryProof(work.id, work.saga.itemManifestSha256(), target.name()), "")
                .whenComplete((result, failure) -> main(() -> {
                    if (failure != null || result == null || !result.accepted()) { hold(work, "Chest transition failed", failure); return; }
                    work.saga = result.saga().orElseThrow(); continuation.run();
                }));
    }

    private void settle(Work work) {
        store().settleEscrowed(work.id).whenComplete((result, failure) -> main(() -> {
            if (failure != null || result == null) { hold(work, "Chest payment outcome unavailable", failure); return; }
            if (result.accepted() && result.saga().orElseThrow().state() == SellSagaState.COMPLETED) {
                work.saga = result.saga().orElseThrow();
                sell.chestCompleted(result);
                release(work, true);
            } else if (result.saga().map(s -> s.state() == SellSagaState.RETURN_PENDING).orElse(false)) recover(work);
            else hold(work, "Chest payment retained for recovery", null);
        }));
    }

    private void release(Work work, boolean success) {
        store().releaseChest(work.id).whenComplete((result, failure) -> main(() -> {
            if (failure != null || result == null || !result.accepted()) { hold(work, "Chest release failed", failure); return; }
            if (success) work.total = Math.addExact(work.total, work.saga.total().cents());
            work.id = null;
            if (success && !work.recovery) next(work); else finish(work, success);
        }));
    }

    private void finish(Work work, boolean success) {
        work.positions.forEach(p -> locked.remove(p, work));
        plugin.chunkTickets().release(work);
        Player player = work.player == null ? null : Bukkit.getPlayer(work.player);
        if (player != null) sell.chestFeedback(player, work.total > 0 ? "success" : success ? "empty" : "busy", work.total);
    }

    private void hold(Work work, String message, Throwable failure) {
        plugin.getLogger().log(Level.SEVERE, message + " [Sell Axe " + work.id + ", " + work.positions + "]", failure);
        Player player = work.player == null ? null : Bukkit.getPlayer(work.player);
        if (player != null) sell.chestFeedback(player, "busy", 0);
        // Exact source remains locked and durable. A restart retries the immutable operation.
    }

    private static ChestSalePlan.Position position(Block block) {
        return new ChestSalePlan.Position(block.getWorld().getUID(), block.getX(), block.getY(), block.getZ());
    }

    private static List<ChestSalePlan.Position> positions(Inventory inventory) {
        // No block-state snapshot: this runs for every hopper transfer and click.
        InventoryHolder holder = inventory.getHolder(false);
        if (holder instanceof Chest chest) return List.of(position(chest.getBlock()));
        if (holder instanceof DoubleChest doubleChest && doubleChest.getLeftSide() instanceof Chest left
                && doubleChest.getRightSide() instanceof Chest right) {
            return List.of(position(left.getBlock()), position(right.getBlock()));
        }
        return List.of();
    }

    /** Every chest is guarded only until the journal has been read (or can never be). */
    private boolean guardingAllChests() {
        return !loaded && !journalAbandoned;
    }

    private boolean guarded(Block block) {
        return locked.containsKey(position(block))
                || guardingAllChests() && block.getState(false) instanceof Chest;
    }
    boolean guarded(Inventory inventory) {
        // Hot path: InventoryMoveItemEvent fires for every hopper tick.
        if (locked.isEmpty() && !guardingAllChests()) return false;
        List<ChestSalePlan.Position> positions = positions(inventory);
        return !positions.isEmpty() && (guardingAllChests() || positions.stream().anyMatch(locked::containsKey));
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void guardOpen(InventoryOpenEvent e) { if (guarded(e.getInventory())) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void guardClick(InventoryClickEvent e) { if (guarded(e.getView().getTopInventory())) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void guardDrag(InventoryDragEvent e) { if (guarded(e.getView().getTopInventory())) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void guardMove(InventoryMoveItemEvent e) { if (guarded(e.getSource()) || guarded(e.getDestination())) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void guardPickup(InventoryPickupItemEvent e) { if (guarded(e.getInventory())) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void guardBreak(BlockBreakEvent e) { if (guarded(e.getBlock())) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void guardBurn(BlockBurnEvent e) { if (guarded(e.getBlock())) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void guardEntityChange(EntityChangeBlockEvent e) { if (guarded(e.getBlock())) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void guardExplosion(EntityExplodeEvent e) { e.blockList().removeIf(this::guarded); }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void guardExplosion(BlockExplodeEvent e) { e.blockList().removeIf(this::guarded); }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void guardPlace(BlockPlaceEvent e) {
        for (BlockFace face : List.of(BlockFace.SELF, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST)) {
            if (guarded(e.getBlock().getRelative(face))) { e.setCancelled(true); return; }
        }
    }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void guardUnload(WorldUnloadEvent e) {
        if (locked.keySet().stream().anyMatch(p -> p.world().equals(e.getWorld().getUID()))) e.setCancelled(true);
    }

    private void main(Runnable task) { if (!stopped && plugin.isEnabled()) plugin.getServer().getScheduler().runTask(plugin, () -> { if (!stopped) task.run(); }); }
    private void later(Runnable task, long delay) { if (!stopped) plugin.getServer().getScheduler().runTaskLater(plugin, () -> { if (!stopped) task.run(); }, delay); }

    static final class Work {
        final List<ChestSalePlan.Position> positions;
        final Set<Integer> retainedShells;
        final boolean recovery;
        UUID player;
        UUID id;
        ChestSalePlan plan;
        SellSagaSnapshot saga;
        long total;
        Work(List<ChestSalePlan.Position> positions, UUID player, Set<Integer> retainedShells) {
            this.positions = positions; this.player = player; this.retainedShells = retainedShells;
            recovery = player == null;
        }
    }
}
