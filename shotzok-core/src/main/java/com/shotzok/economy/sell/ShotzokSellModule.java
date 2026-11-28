package com.shotzok.economy.sell;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.BedrockClients;
import com.shotzok.core.sound.ConfiguredSound;
import com.shotzok.core.text.ConfigText;
import com.shotzok.core.text.ConfiguredLore;
import com.shotzok.core.ui.EconomyUiOrigin;
import com.shotzok.core.ui.EconomyUiNavigation;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.MoneyServiceState;
import com.shotzok.economy.money.ShotzokMoneyModule;
import com.shotzok.keyshop.provenance.KeyShopProvenanceService;
import java.io.IOException;
import java.security.MessageDigest;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.logging.Level;
import io.papermc.paper.persistence.PersistentDataContainerView;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityShootBowEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerEditBookEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerInteractAtEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerItemDamageEvent;
import org.bukkit.event.player.PlayerItemMendEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerKickEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/**
 * Main-thread inventory coordinator for the durable sell saga.
 *
 * <p>The top inventory is a real vanilla chest. Before it opens, an exact
 * durable baseline of the player's 36 storage slots is committed to SQLite.
 * Vanilla then owns click, drag, Shift-click and double-click behavior. On
 * close, the chest contents become durable escrow before Money can settle.</p>
 */
public final class ShotzokSellModule implements Listener {
    public static final String USE_PERMISSION = "shotzokcore.sell.use";
    public static final String RELOAD_PERMISSION = "shotzokcore.sell.reload";
    static final int INVENTORY_SIZE = SellPreparedSale.MAXIMUM_NATIVE_ITEMS;
    private static final int HISTORY_PAGE_SIZE = 45;
    private static final java.text.NumberFormat HISTORY_COUNT =
            java.text.NumberFormat.getIntegerInstance(java.util.Locale.US);
    /** The receipt store rejects any page larger than this. */
    private static final int HISTORY_SCAN_PAGE_SIZE = 100;
    private static final int HISTORY_MAXIMUM_SCANNED_RECEIPTS = 20_000;
    private static final DateTimeFormatter HISTORY_TIME = DateTimeFormatter
            .ofPattern("yyyy-MM-dd HH:mm")
            .withZone(ZoneId.systemDefault());
    private static final int FAST_RECOVERY_ATTEMPTS = 20;
    // Retained only for backwards-compatible private test helpers; native sessions do not use it.
    private static final long SHIFT_DOUBLE_CLICK_WINDOW_NANOS = 500_000_000L;

    private final ShotzokCorePlugin plugin;
    private final ShotzokMoneyModule moneyModule;
    private final KeyShopProvenanceService keyShopProvenance;
    private final Map<UUID, Session> sessions = new HashMap<>();
    private final Map<UUID, SellHistorySession> historySessions = new HashMap<>();
    private final Set<UUID> openingSessions = new HashSet<>();
    private final Map<UUID, NativeSaleLink> nativeSessionBySale = new HashMap<>();
    private final Map<UUID, SellNavigation> saleNavigations = new HashMap<>();
    private final Set<UUID> playerDataBarriers = new HashSet<>();

    public boolean inventoryBlocked(UUID playerId) {
        return playerDataBarriers.contains(playerId) || sessions.containsKey(playerId)
                || openingSessions.contains(playerId);
    }

    public boolean chestInventoryBlocked(Inventory inventory) {
        return sellAxe != null && sellAxe.guarded(inventory);
    }
    private final Set<UUID> playerDataVerificationInFlight = new HashSet<>();
    private final Set<UUID> combatClosingSessions = new HashSet<>();
    private final Map<UUID, SellClientReservationView> clientReservationViews =
            new ConcurrentHashMap<>();
    // Written on the server thread, read by the packet projection listener.
    private final Map<UUID, UUID> bedrockSellViews = new ConcurrentHashMap<>();
    private final SellFeedbackDeduplicator feedbackDeduplicator =
            new SellFeedbackDeduplicator();
    private final NamespacedKey controlKey;
    private final NamespacedKey placeholderSaleKey;
    private final NamespacedKey placeholderOrdinalKey;
    private final NamespacedKey placeholderManifestKey;
    private final NamespacedKey recoverySaleKey;
    private final NamespacedKey recoveryPhaseKey;
    private final NamespacedKey recoveryManifestKey;
    private final SellShulkerTransfer shulkerTransfer;

    private volatile boolean accepting;
    private volatile SellConfig config;
    private SellEligibilityPolicy eligibility;
    private SellAxeListener sellAxe;
    /** Decides whether timed Keyshop gear submitted to /sell has run out. */
    private final com.shotzok.keyshop.expiry.ExpiredGearReaper expiredGear;
    private PlayerDataDurabilityVerifier playerDataVerifier;

    public ShotzokSellModule(
            ShotzokCorePlugin plugin,
            ShotzokMoneyModule moneyModule,
            KeyShopProvenanceService keyShopProvenance
    ) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.moneyModule = Objects.requireNonNull(moneyModule, "moneyModule");
        this.keyShopProvenance = keyShopProvenance;
        this.expiredGear = new com.shotzok.keyshop.expiry.ExpiredGearReaper(
                keyShopProvenance, plugin::notifyGearExpired);
        this.controlKey = new NamespacedKey(plugin, "sell_ui_control");
        this.placeholderSaleKey = new NamespacedKey(plugin, "sell_escrow_sale");
        this.placeholderOrdinalKey = new NamespacedKey(plugin, "sell_escrow_ordinal");
        this.placeholderManifestKey = new NamespacedKey(plugin, "sell_escrow_manifest");
        this.recoverySaleKey = new NamespacedKey(plugin, "sell_recovery_sale");
        this.recoveryPhaseKey = new NamespacedKey(plugin, "sell_recovery_phase");
        this.recoveryManifestKey = new NamespacedKey(plugin, "sell_recovery_manifest");
        this.shulkerTransfer = new SellShulkerTransfer(
                new NamespacedKey(plugin, "sell_shulker_remainder"),
                new NamespacedKey(plugin, "sell_shulker_content"));
    }

    public void onEnable() {
        requirePrimaryThread();
        try {
            this.config = new SellConfigLoader(plugin).load();
        } catch (IOException | RuntimeException exception) {
            accepting = false;
            plugin.getLogger().log(
                    Level.SEVERE,
                    "Sell is unavailable because sell.yml failed strict validation.",
                    exception);
            return;
        }
        if (!config.enabled()) {
            plugin.getLogger().warning("Sell is disabled by sell.yml.");
            return;
        }
        if (moneyModule.config().isEmpty()) {
            plugin.getLogger().severe(
                    "Sell is unavailable because the Phase 1 Money configuration "
                            + "is unavailable.");
            return;
        }
        var moneyConfig = moneyModule.config().orElseThrow();
        long maximumTransaction = moneyConfig.maximumTransaction().cents();
        if (config.prices().unitPrices().values().stream()
                .anyMatch(price -> price.cents() > maximumTransaction)) {
            accepting = false;
            plugin.getLogger().severe(
                    "Sell is unavailable because at least one unit price exceeds "
                            + "the configured Money transaction maximum.");
            return;
        }
        List<World> worlds = plugin.getServer().getWorlds();
        if (worlds.isEmpty() || worlds.getFirst().getEnvironment() != World.Environment.NORMAL) {
            accepting = false;
            plugin.getLogger().severe(
                    "Sell is unavailable because the primary normal world/playerdata "
                            + "location cannot be established.");
            return;
        }
        try {
            World primaryWorld = worlds.getFirst();
            this.playerDataVerifier = new PlayerDataFileDurabilityVerifier(
                    plugin.getServer().getWorldContainer().toPath(),
                    primaryWorld.getWorldFolder().toPath().resolve("playerdata"),
                    Math.min(moneyConfig.queueCapacity(), 1_024),
                    plugin.getLogger());
        } catch (IOException | RuntimeException exception) {
            accepting = false;
            plugin.getLogger().log(
                    Level.SEVERE,
                    "Sell is unavailable because the primary playerdata durability "
                            + "verifier failed closed.",
                    exception);
            return;
        }
        this.eligibility = new SellEligibilityPolicy(keyShopProvenance);
        this.accepting = true;
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        sellAxe = new SellAxeListener(plugin, this, moneyModule, keyShopProvenance, shulkerTransfer);
        sellAxe.enable();
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
            for (Player player : plugin.getServer().getOnlinePlayers()) {
                playerDataBarriers.add(player.getUniqueId());
                recoverPlayer(player, 0);
            }
        }, 40L);
        plugin.getLogger().info("Sell catalogue loaded with "
                + config.prices().unitPrices().size() + " explicit positive Material prices ["
                + config.prices().fingerprint() + "].");
    }

    public void onDisable() {
        requirePrimaryThread();
        accepting = false;
        if (sellAxe != null) sellAxe.disable();
        for (Session session : List.copyOf(sessions.values())) {
            if (isSellView(session.player())) {
                session.player().closeInventory();
            }
            // A cursor parked by a PLAYER close in the tick before shutdown is
            // otherwise only in memory. Hand it back as Paper would have; the
            // still-OPEN journal then recovers this session on the next join.
            ItemStack parked = session.takeParkedCursor();
            if (parked != null && session.player().isOnline()) {
                returnOrDropNativeItems(session.player(), List.of(parked));
            }
        }
        for (SellHistorySession history : List.copyOf(historySessions.values())) {
            if (history.player().isOnline()) {
                history.player().closeInventory();
            }
        }
        historySessions.clear();
        sessions.clear();
        openingSessions.clear();
        nativeSessionBySale.clear();
        saleNavigations.clear();
        combatClosingSessions.clear();
        clientReservationViews.clear();
        bedrockSellViews.clear();
        PlayerDataDurabilityVerifier verifier = playerDataVerifier;
        playerDataVerifier = null;
        if (verifier != null) {
            int timeout = moneyModule.config()
                    .map(value -> value.shutdownTimeoutMillis())
                    .orElse(5_000);
            PlayerDataDurabilityVerifier.ShutdownResult result =
                    verifier.shutdown(timeout);
            if (!result.clean() || result.abandonedTasks() != 0) {
                plugin.getLogger().severe(
                        "Sell playerdata verifier shutdown retained "
                                + playerDataBarriers.size() + " guarded player(s) and abandoned "
                                + result.abandonedTasks() + " verification task(s). "
                                + "Their durable sagas remain recoverable after restart.");
            }
        }
        HandlerList.unregisterAll(this);
    }

    public boolean onCommand(CommandSender sender, String[] args) {
        if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
            reloadConfig(sender);
            return true;
        }
        boolean fromMenu = args.length >= 1 && args[0].equals("__menu");
        int commandIndex = fromMenu ? 1 : 0;
        EconomyUiOrigin origin = fromMenu
                ? EconomyUiOrigin.MAIN_MENU : EconomyUiOrigin.DIRECT;
        if (args.length == commandIndex + 1
                && args[commandIndex].equalsIgnoreCase("history")) {
            return openHistory(sender, origin);
        }
        if (args.length > commandIndex) {
            if (sender instanceof Player player) {
                String usage = config == null
                        ? "&cUsage: /sell [history]"
                        : config.history().usage();
                player.sendActionBar(ConfigText.parse(usage));
            }
            return true;
        }
        return begin(sender, origin, null);
    }

    public List<String> onTabComplete(CommandSender sender, String[] args) {
        if (args.length == 1) {
            String prefix = args[0].toLowerCase(java.util.Locale.ROOT);
            List<String> options = new ArrayList<>();
            if (sender.hasPermission(USE_PERMISSION) && "history".startsWith(prefix)) {
                options.add("history");
            }
            if (sender.hasPermission(RELOAD_PERMISSION) && "reload".startsWith(prefix)) {
                options.add("reload");
            }
            return List.copyOf(options);
        }
        return List.of();
    }

    private boolean openHistory(CommandSender sender, EconomyUiOrigin origin) {
        requirePrimaryThread();
        if (!(sender instanceof Player player)) {
            sender.sendMessage(ConfigText.parse("&cOnly players can use /sell history."));
            return true;
        }
        if (config == null || !accepting) {
            unavailable(player);
            return true;
        }
        if (!player.hasPermission(USE_PERMISSION)) {
            message(player, config.noPermissionMessage(), Map.of());
            return true;
        }
        if (moneyModule.sellPersistence().isEmpty()) {
            unavailable(player);
            return true;
        }
        if (playerDataBarriers.contains(player.getUniqueId())
                || sessions.containsKey(player.getUniqueId())
                || openingSessions.contains(player.getUniqueId())) {
            unavailable(player);
            return true;
        }
        SellHistoryConfig history = config.history();
        UUID sessionId = UUID.randomUUID();
        SellHistoryHolder holder = new SellHistoryHolder(sessionId);
        Inventory inventory = Bukkit.createInventory(
                holder,
                54,
                ConfigText.parse(history.title(), Map.of("%page%", "1")));
        holder.attach(inventory);
        SellHistorySession session = new SellHistorySession(
                sessionId, player, inventory, origin);
        historySessions.put(player.getUniqueId(), session);
        if (player.openInventory(inventory) == null
                || player.getOpenInventory().getTopInventory() != inventory) {
            // A cancelled InventoryOpenEvent: do not leave an orphaned history
            // session loading receipts into a window nobody sees.
            historySessions.remove(player.getUniqueId(), session);
            unavailable(player);
            return true;
        }
        sound(player, history.sounds().open());
        loadHistory(session);
        return true;
    }

    private void loadHistory(SellHistorySession session) {
        if (session.loading()
                || historySessions.get(session.player().getUniqueId()) != session) {
            return;
        }
        session.loading(true);
        CompletedSellReceiptService persistence = moneyModule.sellPersistence().orElse(null);
        if (persistence == null) {
            session.loading(false);
            unavailable(session.player());
            return;
        }
        UUID playerId = session.player().getUniqueId();
        collectReceipts(persistence, playerId, 0L, new ArrayList<>())
                .whenComplete((scan, failure) -> onMain(() -> {
                    session.loading(false);
                    if (historySessions.get(playerId) != session) {
                        return;
                    }
                    if (failure != null || scan == null) {
                        unavailable(session.player());
                        return;
                    }
                    SellMaterialTotals totals =
                            SellMaterialTotals.fold(scan.receipts(), scan.complete());
                    session.receiptsScanned(totals.receiptsScanned());
                    session.complete(totals.complete());
                    int from = Math.min(
                            session.page() * HISTORY_PAGE_SIZE, totals.rows().size());
                    int to = Math.min(from + HISTORY_PAGE_SIZE, totals.rows().size());
                    session.rows(totals.rows().subList(from, to));
                    session.hasNext(to < totals.rows().size());
                    renderHistory(session);
                }));
    }

    /**
     * Pages every completed receipt for the player so the totals are lifetime
     * rather than "this page". The scan is bounded: if it stops early the GUI
     * says so instead of presenting a partial figure as a lifetime one.
     */
    private CompletableFuture<ReceiptScan> collectReceipts(
            CompletedSellReceiptService persistence,
            UUID playerId,
            long before,
            List<CompletedSellReceipt> collected
    ) {
        return persistence.recentReceipts(playerId, before, HISTORY_SCAN_PAGE_SIZE)
                .thenCompose(page -> {
                    if (page == null || page.isEmpty()) {
                        return CompletableFuture.completedFuture(
                                new ReceiptScan(collected, true));
                    }
                    collected.addAll(page);
                    if (page.size() < HISTORY_SCAN_PAGE_SIZE) {
                        return CompletableFuture.completedFuture(
                                new ReceiptScan(collected, true));
                    }
                    if (collected.size() >= HISTORY_MAXIMUM_SCANNED_RECEIPTS) {
                        return CompletableFuture.completedFuture(
                                new ReceiptScan(collected, false));
                    }
                    return collectReceipts(
                            persistence,
                            playerId,
                            collected.getLast().sequence(),
                            collected);
                });
    }

    private record ReceiptScan(
            List<CompletedSellReceipt> receipts, boolean complete) {
    }

    private void renderHistory(SellHistorySession session) {
        SellHistoryConfig history = config.history();
        session.inventory().clear();
        for (int slot = 0; slot < session.rows().size(); slot++) {
            session.inventory().setItem(slot, historyMaterial(
                    session.rows().get(slot), history));
        }
        if (session.rows().isEmpty()) {
            session.inventory().setItem(
                    history.emptySlot(), historyButton(history.empty(), Map.of()));
        }
        Map<String, String> page = Map.of(
                "%page%", String.valueOf(session.page() + 1),
                "%scanned%", HISTORY_COUNT.format(session.receiptsScanned()));
        if (session.player().getOpenInventory().getTopInventory() == session.inventory()) {
            session.player().getOpenInventory().setTitle(
                    ConfigText.legacySection(history.title(), page));
        }
        session.inventory().setItem(
                history.previousSlot(), historyButton(history.previous(), page));
        session.inventory().setItem(
                history.refreshSlot(), historyButton(history.refresh(), page));
        session.inventory().setItem(
                history.nextSlot(), historyButton(history.next(), page));
        session.inventory().setItem(
                history.backSlot(), historyButton(history.back(), page));
    }

    private ItemStack historyMaterial(
            SellMaterialTotals.Row row,
            SellHistoryConfig history
    ) {
        Material material = Material.matchMaterial(row.materialKey());
        if (material == null || !material.isItem() || material.isAir()) {
            material = history.multipleItemsMaterial();
        }
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        Map<String, String> values = Map.of(
                "%material%", readableMaterial(row.materialKey()),
                "%quantity%", HISTORY_COUNT.format(row.quantity()),
                "%total%", SellValueFormatter.compact(
                        row.total(), config.currencySymbol()),
                "%sales%", HISTORY_COUNT.format(row.sales()),
                "%time%", HISTORY_TIME.format(row.lastSoldAt()));
        meta.customName(ConfigText.item(history.receiptName(), values));
        meta.lore(ConfiguredLore.renderItems(history.receiptLore(), values));
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack historyButton(
            SellHistoryButton configured,
            Map<String, String> values
    ) {
        ItemStack item = new ItemStack(configured.material());
        ItemMeta meta = item.getItemMeta();
        meta.customName(ConfigText.item(configured.name(), values));
        meta.lore(ConfiguredLore.renderItems(configured.lore(), values));
        item.setItemMeta(meta);
        return item;
    }

    private static String readableMaterial(String materialKey) {
        String key = materialKey.contains(":")
                ? materialKey.substring(materialKey.indexOf(':') + 1)
                : materialKey;
        String[] words = key.split("_");
        StringBuilder result = new StringBuilder();
        for (String word : words) {
            if (!result.isEmpty()) result.append(' ');
            if (!word.isEmpty()) {
                result.append(Character.toUpperCase(word.charAt(0)))
                        .append(word.substring(1).toLowerCase(java.util.Locale.ROOT));
            }
        }
        return result.toString();
    }

    private void handleHistoryClick(SellHistorySession session, int slot) {
        if (session.loading()) {
            return;
        }
        SellHistoryConfig history = config.history();
        if (slot == history.previousSlot()) {
            if (session.page() > 0) {
                sound(session.player(), history.sounds().pagePrevious());
                session.page(session.page() - 1);
                loadHistory(session);
            }
        } else if (slot == history.nextSlot()) {
            if (session.hasNext()) {
                sound(session.player(), history.sounds().pageNext());
                session.page(session.page() + 1);
                loadHistory(session);
            }
        } else if (slot == history.refreshSlot()) {
            sound(session.player(), history.sounds().refresh());
            loadHistory(session);
        } else if (slot == history.backSlot()) {
            sound(session.player(), history.sounds().back());
            historySessions.remove(session.player().getUniqueId(), session);
            session.player().closeInventory();
            plugin.getServer().getScheduler().runTask(
                    plugin, () -> begin(session.player(), session.origin(), null));
        }
    }

    private void reloadConfig(CommandSender sender) {
        requirePrimaryThread();
        if (!sender.hasPermission(RELOAD_PERMISSION)) {
            sender.sendMessage(ConfigText.parse("&cYou do not have permission."));
            return;
        }
        if (config == null || !accepting || playerDataVerifier == null) {
            sender.sendMessage(ConfigText.parse(
                    "&cSell is not active; fix sell.yml and restart the server."));
            return;
        }
        if (reloadBusy()) {
            sender.sendMessage(ConfigText.parse(
                    "&eSell is processing player data. Try the reload again shortly."));
            return;
        }

        SellConfig candidate;
        try {
            candidate = new SellConfigLoader(plugin).load();
            if (candidate.enabled() != config.enabled()) {
                sender.sendMessage(ConfigText.parse(
                        "&eChanging Sell enabled state requires a full restart."));
                return;
            }
            long maximumTransaction = moneyModule.config().orElseThrow()
                    .maximumTransaction().cents();
            if (candidate.prices().unitPrices().values().stream()
                    .anyMatch(price -> price.cents() > maximumTransaction)) {
                throw new IOException(
                        "At least one Sell unit price exceeds the Money transaction maximum.");
            }
        } catch (IOException | RuntimeException exception) {
            plugin.getLogger().log(
                    Level.SEVERE,
                    "Sell reload rejected; the previous immutable config remains active.",
                    exception);
            sender.sendMessage(ConfigText.parse(
                    "&cSell reload failed. The old config is still active; check console."));
            return;
        }

        config = candidate;
        plugin.refreshSellDependentsAfterConfigReload();
        plugin.getLogger().info("Sell reloaded with "
                + candidate.prices().unitPrices().size()
                + " explicit positive Material prices ["
                + candidate.prices().fingerprint() + "].");
        sender.sendMessage(ConfigText.parse("&aSell config reloaded safely."));
    }

    private boolean reloadBusy() {
        return !sessions.isEmpty()
                || !historySessions.isEmpty()
                || !openingSessions.isEmpty()
                || !nativeSessionBySale.isEmpty()
                || !saleNavigations.isEmpty()
                || !playerDataBarriers.isEmpty()
                || !playerDataVerificationInFlight.isEmpty()
                || !combatClosingSessions.isEmpty()
                || !clientReservationViews.isEmpty();
    }

    public void openFromAuction(Player player, Runnable returnToAuction) {
        begin(
                player,
                EconomyUiOrigin.AUCTION,
                Objects.requireNonNull(returnToAuction, "returnToAuction"));
    }

    private boolean begin(
            CommandSender sender,
            EconomyUiOrigin origin,
            Runnable returnAction
    ) {
        requirePrimaryThread();
        if (!(sender instanceof Player player)) {
            message(sender, config == null
                    ? new SellMessage(
                            "<red>Only players can use /sell.",
                            SellMessageDelivery.ACTION_BAR)
                    : config.playerOnlyMessage(), Map.of());
            return true;
        }
        if (config == null || !accepting) {
            unavailable(player);
            scheduleInitialNavigation(player, origin, returnAction);
            return true;
        }
        if (!player.hasPermission(USE_PERMISSION)) {
            message(player, config.noPermissionMessage(), Map.of());
            scheduleInitialNavigation(player, origin, returnAction);
            return true;
        }
        if (moneyModule.service().map(service -> service.state() != MoneyServiceState.READY).orElse(true)
                || moneyModule.sellPersistence().isEmpty()) {
            unavailable(player);
            scheduleInitialNavigation(player, origin, returnAction);
            return true;
        }
        if (sessions.containsKey(player.getUniqueId())
                || openingSessions.contains(player.getUniqueId())) {
            unavailable(player);
            scheduleInitialNavigation(player, origin, returnAction);
            return true;
        }

        message(player, config.preparingMessage(), Map.of());
        SellPersistenceService persistence = moneyModule.sellPersistence().orElseThrow();
        persistence.activeSale(player.getUniqueId()).whenComplete((active, failure) ->
                onMain(() -> {
                    if (failure != null || !accepting || !player.isOnline()) {
                        unavailable(player);
                        scheduleInitialNavigation(player, origin, returnAction);
                        return;
                    }
                    if (active.isPresent()) {
                        message(player, config.retainedMessage(), Map.of());
                        rememberNavigation(
                                active.get().saleId(),
                                player,
                                origin,
                                returnAction);
                        recover(player, active.get());
                        return;
                    }
                    open(player, origin, returnAction);
                }));
        return true;
    }

    public SellPriceSnapshot priceSnapshot() {
        SellConfig current = config;
        if (current == null) {
            throw new IllegalStateException("Sell catalogue is unavailable.");
        }
        return current.prices();
    }

    void chestFeedback(Player player, String status, long cents) {
        SellMessage text = status.equals("success") ? config.successMessage()
                : status.equals("empty") ? config.emptyMessage() : config.retainedMessage();
        message(player, text, Map.of("total", SellValueFormatter.compact(MoneyAmount.ofCents(cents), config.currencySymbol())));
        sound(player, status.equals("success") ? config.successSound() : config.failureSound());
    }

    void chestCompleted(SellStorageResult result) {
        plugin.refreshMoneyPresentation(result.saga().orElseThrow().playerId());
        if (shouldPublishLiveReceipt(result)) publishDurableReceipt(result.saga().orElseThrow().saleId());
    }

    /** Owner control over the packet-only worth line. */
    public SellWorthProjectionConfig worthProjection() {
        return config.worthProjection();
    }

    public boolean isCatalogueReady() {
        return accepting && config != null && playerDataVerifier != null;
    }

    public String currencySymbol() {
        SellConfig current = config;
        if (current == null) {
            throw new IllegalStateException("Sell catalogue is unavailable.");
        }
        return current.currencySymbol();
    }

    /**
     * Returns an immutable projection safe for PacketEvents' network threads.
     */
    public Optional<SellClientReservationView> clientReservationView(UUID playerId) {
        return Optional.ofNullable(clientReservationViews.get(playerId));
    }

    public boolean isControlItem(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return false;
        }
        Byte marker = stack.getPersistentDataContainer().get(
                controlKey,
                PersistentDataType.BYTE);
        return marker != null && marker == (byte) 1;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (event.getView().getTopInventory().getHolder(false)
                instanceof SellHistoryHolder holder) {
            event.setCancelled(true);
            SellHistorySession history = historySessions.get(player.getUniqueId());
            if (history != null && history.sessionId().equals(holder.sessionId())
                    && event.getClickedInventory() == history.inventory()) {
                handleHistoryClick(history, event.getSlot());
            }
            return;
        }
        if (playerDataBarriers.contains(player.getUniqueId())) {
            event.setCancelled(true);
            return;
        }
        Session session = sessionFrom(event.getView().getTopInventory()).orElse(null);
        if (session == null) {
            return;
        }
        if (!session.playerId().equals(player.getUniqueId())) {
            event.setCancelled(true);
            return;
        }
        if (session.phase() != SessionPhase.RESERVING) {
            event.setCancelled(true);
            return;
        }
        ClickType click = event.getClick();
        if (bedrockSellView(player.getUniqueId())) {
            scheduleNativeInventoryResync(player, session);
        }
        if (leavesTrackedSellArea(event)) {
            event.setCancelled(true);
            return;
        }
        if (click == ClickType.DOUBLE_CLICK) {
            scheduleNativeInventoryResync(player, session);
        }
    }

    /**
     * Click routes that would move an item out of, or rewrite an item inside,
     * the 36 journaled storage slots plus the Sell chest.
     *
     * <p>Rollback compares the journaled baseline with what it can observe in
     * exactly that area. An item swapped into the offhand ({@code F} over a
     * slot is an inventory click, not a {@link PlayerSwapHandItemsEvent}) or
     * stuffed into a bundle has left the observable area, so the vanilla
     * behaviour of both is refused for the whole reservation. Pickup, place,
     * shift-click, number-key hotbar swaps and double-click collection stay
     * vanilla, which is what Mouse Tweaks relies on.
     */
    static boolean leavesTrackedSellArea(InventoryClickEvent event) {
        ClickType click = event.getClick();
        if (click == ClickType.DROP
                || click == ClickType.CONTROL_DROP
                || click == ClickType.CREATIVE
                || click == ClickType.MIDDLE
                || click == ClickType.WINDOW_BORDER_LEFT
                || click == ClickType.WINDOW_BORDER_RIGHT
                || click == ClickType.SWAP_OFFHAND
                || click == ClickType.UNKNOWN) {
            return true;
        }
        int hotbarButton = event.getHotbarButton();
        if (click == ClickType.NUMBER_KEY && (hotbarButton < 0 || hotbarButton > 8)) {
            return true;
        }
        InventoryAction action = event.getAction();
        if (action != null) {
            switch (action) {
                case PICKUP_FROM_BUNDLE, PICKUP_ALL_INTO_BUNDLE, PICKUP_SOME_INTO_BUNDLE,
                        PLACE_FROM_BUNDLE, PLACE_ALL_INTO_BUNDLE, PLACE_SOME_INTO_BUNDLE,
                        UNKNOWN -> {
                    return true;
                }
                default -> {
                }
            }
        }
        // Defence in depth: vanilla bundle insert/extract is always a right
        // click with a bundle on either side. Left-click moves of a bundle stay
        // allowed so empty bundles remain sellable.
        return (click == ClickType.RIGHT || click == ClickType.SHIFT_RIGHT)
                && (isBundle(event.getCursor()) || isBundle(event.getCurrentItem()));
    }

    private static boolean isBundle(ItemStack stack) {
        return stack != null && stack.getType() != null
                && stack.getType().name().endsWith("BUNDLE");
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder(false)
                instanceof SellHistoryHolder) {
            event.setCancelled(true);
            return;
        }
        if (event.getWhoClicked() instanceof Player player
                && playerDataBarriers.contains(player.getUniqueId())) {
            event.setCancelled(true);
            return;
        }
        Session session = sessionFrom(event.getView().getTopInventory()).orElse(null);
        if (session == null) {
            return;
        }
        if (!(event.getWhoClicked() instanceof Player player)
                || !session.playerId().equals(player.getUniqueId())
                || session.phase() != SessionPhase.RESERVING) {
            event.setCancelled(true);
            return;
        }
        scheduleNativeInventoryResync(player, session);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onBarrierInventoryOpen(InventoryOpenEvent event) {
        if (event.getPlayer() instanceof Player player) {
            if (playerDataBarriers.contains(player.getUniqueId())) {
                event.setCancelled(true);
                return;
            }
            Session session = sessions.get(player.getUniqueId());
            if (session != null && event.getInventory() != session.inventory()) {
                event.setCancelled(true);
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onBarrierDrop(PlayerDropItemEvent event) {
        if (playerDataBarriers.contains(event.getPlayer().getUniqueId())
                || sessions.containsKey(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onBarrierSwap(PlayerSwapHandItemsEvent event) {
        if (playerDataBarriers.contains(event.getPlayer().getUniqueId())
                || sessions.containsKey(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onBarrierInteract(PlayerInteractEvent event) {
        if (playerDataBarriers.contains(event.getPlayer().getUniqueId())
                || sessions.containsKey(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onBarrierInteractEntity(PlayerInteractEntityEvent event) {
        if (playerDataBarriers.contains(event.getPlayer().getUniqueId())
                || sessions.containsKey(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onBarrierInteractAtEntity(PlayerInteractAtEntityEvent event) {
        if (playerDataBarriers.contains(event.getPlayer().getUniqueId())
                || sessions.containsKey(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onBarrierArmorStand(PlayerArmorStandManipulateEvent event) {
        if (playerDataBarriers.contains(event.getPlayer().getUniqueId())
                || sessions.containsKey(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onBarrierConsume(PlayerItemConsumeEvent event) {
        if (playerDataBarriers.contains(event.getPlayer().getUniqueId())
                || sessions.containsKey(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onBarrierEditBook(PlayerEditBookEvent event) {
        if (playerDataBarriers.contains(event.getPlayer().getUniqueId())
                || sessions.containsKey(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onBarrierItemDamage(PlayerItemDamageEvent event) {
        if (playerDataBarriers.contains(event.getPlayer().getUniqueId())
                || sessions.containsKey(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onBarrierItemMend(PlayerItemMendEvent event) {
        if (playerDataBarriers.contains(event.getPlayer().getUniqueId())
                || sessions.containsKey(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onBarrierShoot(EntityShootBowEvent event) {
        if (event.getEntity() instanceof Player player
                && (playerDataBarriers.contains(player.getUniqueId())
                || sessions.containsKey(player.getUniqueId()))) {
            event.setCancelled(true);
            event.setConsumeItem(false);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onBarrierPickup(EntityPickupItemEvent event) {
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        UUID playerId = player.getUniqueId();
        if (playerDataBarriers.contains(playerId)) {
            event.setCancelled(true);
            return;
        }
        Session session = sessions.get(playerId);
        if (session == null || event.isCancelled()) {
            return;
        }
        if (session.phase() != SessionPhase.RESERVING) {
            // Closing schedules the submit for the next tick. Until it runs the
            // sale is still being canonicalised against the durable baseline,
            // so a pickup landing in that window pushes the combined contents
            // past 36 slots and the boundary check throws the whole sale away.
            // Refuse the pickup instead; the item stays safely on the ground.
            event.setCancelled(true);
            return;
        }
        // Let vanilla fill any real free player-inventory capacity. The old
        // combined 36-stack check also counted items currently sitting in the
        // Sell chest, so a player who freed a slot by moving an item into
        // /sell still could not pick anything up. Abort and crash recovery now
        // preserve overflow explicitly instead of refusing the pickup.
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onBarrierDamage(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        UUID playerId = player.getUniqueId();
        if (playerDataBarriers.contains(playerId)) {
            event.setCancelled(true);
            return;
        }
        Session session = sessions.get(playerId);
        if (session != null && session.phase() == SessionPhase.RESERVING
                && !event.isCancelled()
                && event.getFinalDamage() >= player.getHealth()) {
            combatClosingSessions.add(playerId);
            player.closeInventory();
            plugin.getServer().getScheduler().runTask(
                    plugin, () -> combatClosingSessions.remove(playerId));
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onBarrierCommand(PlayerCommandPreprocessEvent event) {
        if (playerDataBarriers.contains(event.getPlayer().getUniqueId())
                || sessions.containsKey(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    /**
     * Blocks a teleport only while one would actually be unsafe.
     *
     * <p>The playerdata barrier still cancels outright: that guards the
     * join-time recovery read-back, which must not race a world change.
     *
     * <p>An open Sell menu used to cancel too, which stopped /spawn, /home and
     * accepting a TPA for as long as the menu was open. Only the committed
     * phases actually need that: once the sale is PREPARING or ESCROWING the
     * items are inside the saga and must not move. While the player is merely
     * choosing items the reservation can simply be given back, which is what
     * the MONITOR handler below was always written to do - it just never ran,
     * because this cancelled first.
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onBarrierTeleport(PlayerTeleportEvent event) {
        Player player = event.getPlayer();
        if (playerDataBarriers.contains(player.getUniqueId())) {
            event.setCancelled(true);
            return;
        }
        Session session = sessions.get(player.getUniqueId());
        if (session == null) {
            return;
        }
        if (session.phase() == SessionPhase.PREPARING
                || session.phase() == SessionPhase.ESCROWING) {
            event.setCancelled(true);
            return;
        }
        abortReservation(player);
        player.closeInventory();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onInventoryClose(InventoryCloseEvent event) {
        if (event.getInventory().getHolder(false) instanceof SellInventoryHolder holder
                && bedrockSellViews.remove(event.getPlayer().getUniqueId(), holder.sessionId())
                && event.getPlayer() instanceof Player player) {
            // Restore ordinary tooltips after vanilla has finished closing the chest.
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                if (player.isOnline()) player.updateInventory();
            });
        }
        if (event.getPlayer() instanceof Player player
                && event.getInventory().getHolder(false)
                instanceof SellHistoryHolder holder) {
            SellHistorySession history = historySessions.get(player.getUniqueId());
            if (history != null && history.sessionId().equals(holder.sessionId())
                    && history.inventory() == event.getInventory()) {
                historySessions.remove(player.getUniqueId(), history);
            }
            return;
        }
        Session session = sessionFrom(event.getInventory()).orElse(null);
        if (session == null) {
            return;
        }
        if (session.phase() != SessionPhase.RESERVING) {
            return;
        }
        if (event.getReason() == InventoryCloseEvent.Reason.PLAYER
                && !nativeTopItems(session).isEmpty()) {
            /*
             * InventoryCloseEvent fires before Paper's doCloseContainer, whose
             * AbstractContainerMenu#removed hands the cursor back through
             * Inventory#placeItemBackInInventory. When that does not fit it
             * becomes a PlayerDropItemEvent, which onBarrierDrop cancels while
             * this session exists, and Paper's cancelled-drop fallback
             * addItem()s into the still-full inventory and discards the rest:
             * the stack was destroyed. Take the cursor into the session here
             * instead, so Paper finds nothing to return; the submit below puts
             * it back into the 36 tracked slots or, if it cannot fit, aborts
             * with it included in the observed rollback.
             */
            ItemStack cursor = session.player().getItemOnCursor();
            if (!empty(cursor)) {
                session.parkCursor(cursor);
                session.player().setItemOnCursor(null);
            }
            session.phase(SessionPhase.CLOSING);
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                if (sessions.get(session.playerId()) == session
                        && session.phase() == SessionPhase.CLOSING) {
                    session.player().updateInventory();
                    submitNativeAfterPlayerClose(session);
                }
            });
            return;
        }
        restoreOpenNativeSession(
                session,
                "SESSION_ABORTED",
                false,
                event.getReason() == InventoryCloseEvent.Reason.PLAYER);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        bedrockSellViews.remove(event.getPlayer().getUniqueId());
        historySessions.remove(event.getPlayer().getUniqueId());
        combatClosingSessions.remove(event.getPlayer().getUniqueId());
        discardNavigations(event.getPlayer().getUniqueId());
        abortReservation(event.getPlayer());
        releaseOfflineState(event.getPlayer().getUniqueId());
    }

    /**
     * Drops in-memory guards for a player who has left.
     *
     * <p>The barrier only gates events of an online player, and onJoin
     * re-arms it (at LOWEST, before any other module can touch the inventory)
     * before recovery re-derives everything from SQLite and playerdata. Left
     * in place, a player who quit mid-recovery kept reloadBusy() true, which
     * refused /sell reload until the next restart. Callbacks still in flight
     * converge without the cached links: finishNativeSession and
     * holdNativeSale fall back to a durable lookup.
     */
    private void releaseOfflineState(UUID playerId) {
        playerDataBarriers.remove(playerId);
        nativeSessionBySale.values().removeIf(link -> link.playerId().equals(playerId));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onKick(PlayerKickEvent event) {
        historySessions.remove(event.getPlayer().getUniqueId());
        combatClosingSessions.remove(event.getPlayer().getUniqueId());
        discardNavigations(event.getPlayer().getUniqueId());
        abortReservation(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent event) {
        UUID playerId = event.getEntity().getUniqueId();
        boolean combatClose = combatClosingSessions.remove(playerId);
        if (playerDataBarriers.contains(playerId) && !combatClose) {
            event.setKeepInventory(true);
            event.getDrops().clear();
        }
        discardNavigations(playerId);
        Session session = sessions.get(playerId);
        if (session != null
                && (session.phase() == SessionPhase.RESERVING
                || session.phase() == SessionPhase.CLOSING)
                && !event.isCancelled()
                && !event.getKeepInventory()) {
            // The lethal-damage pre-close in onBarrierDamage covers RESERVING
            // deaths that arrive as damage. A death in the one-tick CLOSING
            // window, or one with no damage event at all, reaches this point
            // with the chest items still in the session.
            abortOpenNativeSessionIntoDrops(session, event.getDrops());
            return;
        }
        abortReservation(event.getEntity());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        discardNavigations(event.getPlayer().getUniqueId());
        abortReservation(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldChange(PlayerChangedWorldEvent event) {
        discardNavigations(event.getPlayer().getUniqueId());
        abortReservation(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent event) {
        playerDataBarriers.add(event.getPlayer().getUniqueId());
        plugin.getServer().getScheduler().runTaskLater(
                plugin,
                () -> recoverPlayer(event.getPlayer(), 0),
                1L);
    }

    private void open(
            Player player,
            EconomyUiOrigin origin,
            Runnable returnAction
    ) {
        requirePrimaryThread();
        if (!accepting
                || plugin.hasBankInventoryTransfer(player.getUniqueId())
                || sessions.containsKey(player.getUniqueId())
                || openingSessions.contains(player.getUniqueId())
                || !empty(player.getItemOnCursor())) {
            unavailable(player);
            scheduleInitialNavigation(player, origin, returnAction);
            return;
        }
        SellPersistenceService persistence = moneyModule.sellPersistence().orElse(null);
        if (persistence == null) {
            unavailable(player);
            scheduleInitialNavigation(player, origin, returnAction);
            return;
        }
        SellInventorySnapshot baseline;
        try {
            baseline = SellInventorySnapshot.capture(player.getInventory());
        } catch (RuntimeException exception) {
            unavailable(player);
            scheduleInitialNavigation(player, origin, returnAction);
            return;
        }
        UUID playerId = player.getUniqueId();
        UUID sessionId = UUID.randomUUID();
        openingSessions.add(playerId);
        /*
         * Acknowledged here rather than when the window appears. Everything
         * above this point is main-thread work; the wait a player notices is
         * the durable baseline below, which commits to a database running
         * synchronous=FULL and so costs an fsync before the chest can open.
         * That wait is the guarantee - without it a crash in the gap loses
         * items - but an unacknowledged one reads as a command that did
         * nothing, and players type it again.
         */
        sound(player, config.openingSound());
        persistence.openNativeSession(
                sessionId,
                playerId,
                baseline.encoded(),
                baseline.sha256()).whenComplete((result, failure) -> onMain(() -> {
                    if (failure != null || result == null || !result.accepted()
                            || !accepting || !player.isOnline()
                            || Bukkit.getPlayer(playerId) != player
                            || sessions.containsKey(playerId)
                            || !empty(player.getItemOnCursor())
                            || !baseline.matches(player.getInventory())) {
                        openingSessions.remove(playerId);
                        if (result != null && result.accepted()) {
                            persistence.transitionNativeSession(
                                    sessionId,
                                    NativeSellSessionState.OPEN,
                                    NativeSellSessionState.RESTORED,
                                    "OPEN_PRECONDITION_CHANGED");
                        }
                        unavailable(player);
                        scheduleInitialNavigation(player, origin, returnAction);
                        return;
                    }
                    playerDataBarriers.add(playerId);
                    try {
                        setRecoveryMarker(
                                player, sessionId, baseline.sha256(), "NATIVE_OPEN");
                        player.saveData();
                    } catch (RuntimeException exception) {
                        failNativeOpen(
                                player, sessionId, origin, returnAction,
                                "NATIVE_OPEN_PLAYERDATA_SAVE_FAILED");
                        return;
                    }
                    verifyPlayerData(
                            player,
                            sessionId,
                            baseline.sha256(),
                            "NATIVE_OPEN",
                            verified -> {
                                if (!verified.verified()
                                        || !accepting
                                        || !player.isOnline()
                                        || Bukkit.getPlayer(playerId) != player
                                        || !baseline.matches(player.getInventory())) {
                                    failNativeOpen(
                                            player, sessionId, origin, returnAction,
                                            verified.verified()
                                                    ? "NATIVE_OPEN_PRECONDITION_CHANGED"
                                                    : "NATIVE_OPEN_NOT_DURABLE");
                                    return;
                                }
                                openingSessions.remove(playerId);
                                playerDataBarriers.remove(playerId);
                                SellInventoryHolder holder =
                                        new SellInventoryHolder(sessionId);
                                Inventory inventory = plugin.getServer().createInventory(
                                        holder,
                                        INVENTORY_SIZE,
                                        ConfigText.parse(config.title()));
                                holder.attach(inventory);
                                Session session = new Session(
                                        sessionId,
                                        player,
                                        inventory,
                                        config.prices(),
                                        baseline,
                                        origin,
                                        returnAction);
                                sessions.put(playerId, session);
                                if (player.openInventory(inventory) == null
                                        || player.getOpenInventory().getTopInventory()
                                        != inventory) {
                                    // Another plugin cancelled InventoryOpenEvent.
                                    // Without this the session stayed RESERVING
                                    // with no window, blocking commands, drops
                                    // and interaction until the player quit.
                                    restoreOpenNativeSession(
                                            session, "NATIVE_OPEN_CANCELLED", false, false);
                                    unavailable(player);
                                    scheduleInitialNavigation(player, origin, returnAction);
                                }
                            });
                }));
    }

    private void failNativeOpen(
            Player player,
            UUID sessionId,
            EconomyUiOrigin origin,
            Runnable returnAction,
            String failureCode
    ) {
        requirePrimaryThread();
        openingSessions.remove(player.getUniqueId());
        playerDataBarriers.remove(player.getUniqueId());
        clearRecoveryMarker(player);
        try {
            player.saveData();
        } catch (RuntimeException exception) {
            plugin.getLogger().log(
                    Level.WARNING,
                    "Could not clear a failed native Sell open marker; recovery remains journaled.",
                    exception);
        }
        SellPersistenceService persistence = moneyModule.sellPersistence().orElse(null);
        if (persistence != null) {
            persistence.transitionNativeSession(
                    sessionId,
                    NativeSellSessionState.OPEN,
                    NativeSellSessionState.RESTORED,
                    failureCode);
        }
        unavailable(player);
        scheduleInitialNavigation(player, origin, returnAction);
    }

    private void pickUpSourceReservation(Session session, int sourceSlot) {
        requirePrimaryThread();
        if (session.cursorSourceSlot() != null
                || session.reservationsBySource().containsKey(sourceSlot)
                || !empty(session.player().getItemOnCursor())) {
            return;
        }
        if (!reserveSource(session, sourceSlot, -1, true)) {
            return;
        }
        try {
            Reservation reservation = session.reservationsBySource().get(sourceSlot);
            ItemStack cursor = cursorClone(reservation.snapshot());
            session.cursorSourceSlot(sourceSlot);
            session.player().setItemOnCursor(cursor);
            refresh(session);
        } catch (RuntimeException exception) {
            session.reservationsBySource().remove(sourceSlot);
            session.cursorSourceSlot(null);
            if (isControlItem(session.player().getItemOnCursor())) {
                session.player().setItemOnCursor(null);
            }
            invalidItem(session);
        }
    }

    private boolean reserveSource(
            Session session,
            int sourceSlot,
            int displaySlot,
            boolean feedback
    ) {
        requirePrimaryThread();
        if (sourceSlot < 0 || sourceSlot >= 36
                || displaySlot < -1 || displaySlot >= INVENTORY_SIZE
                || session.reservationsBySource().containsKey(sourceSlot)
                || (displaySlot >= 0 && reservationAt(session, displaySlot) != null)) {
            return false;
        }
        ItemStack source = session.player().getInventory().getItem(sourceSlot);
        SellEligibilityPolicy.Result allowed = eligibility.evaluate(source, session.prices());
        if (!allowed.sellable()) {
            if (feedback) {
                invalidItem(session);
            }
            return false;
        }
        try {
            ItemStack snapshot = Objects.requireNonNull(source).clone();
            byte[] bytes = snapshot.serializeAsBytes();
            if (bytes.length == 0 || bytes.length > SellPreparedItem.MAXIMUM_SERIALIZED_BYTES) {
                throw new IllegalArgumentException("Serialized item exceeds the escrow bound.");
            }
            long aggregateBytes = bytes.length;
            for (Reservation reserved : session.reservationsBySource().values()) {
                aggregateBytes = Math.addExact(
                        aggregateBytes,
                        reserved.bytes().length);
            }
            if (aggregateBytes > SellPreparedSale.MAXIMUM_AGGREGATE_BYTES) {
                throw new IllegalArgumentException(
                        "Reserved item serializations exceed the per-sale bound.");
            }
            MoneyAmount unit = session.prices().unitPrice(snapshot.getType());
            MoneyAmount line = session.prices().stackValue(
                    snapshot.getType(),
                    snapshot.getAmount());
            session.reservationsBySource().put(
                    sourceSlot,
                    new Reservation(sourceSlot, displaySlot, snapshot, bytes, unit, line));
            total(session);
            return true;
        } catch (RuntimeException exception) {
            session.reservationsBySource().remove(sourceSlot);
            if (feedback) {
                invalidItem(session);
            }
            return false;
        }
    }

    private void quickMoveReservation(
            Session session,
            InventoryClickEvent event,
            int rawSlot
    ) {
        requirePrimaryThread();
        if (session.cursorSourceSlot() != null
                || !empty(session.player().getItemOnCursor())) {
            return;
        }
        if (rawSlot >= 0 && rawSlot < INVENTORY_SIZE) {
            Reservation reservation = reservationAt(session, rawSlot);
            if (reservation != null) {
                session.reservationsBySource().remove(reservation.sourceSlot());
                refresh(session);
            }
            return;
        }
        if (!(event.getClickedInventory() instanceof PlayerInventory)
                || event.getSlot() < 0 || event.getSlot() >= 36) {
            return;
        }
        int displaySlot = firstFreeDisplaySlot(session);
        if (displaySlot >= 0
                && reserveSource(session, event.getSlot(), displaySlot, true)) {
            refresh(session);
        }
    }

    /**
     * Paper exposes Shift+double-left-click as a short sequence of QUICK_MOVE
     * clicks rather than a dedicated ClickType. The first matching Shift-left
     * arms the gesture; only a second click on the same slot inside the client
     * double-click window performs the bounded virtual bulk move. A subsequent
     * DOUBLE_CLICK event can complete the same armed gesture on clients that
     * emit it, but can never arm ordinary non-Shift behavior by itself.
     */
    private void handleShiftDoubleClickCandidate(
            Session session,
            InventoryClickEvent event,
            int rawSlot,
            boolean mayArm
    ) {
        requirePrimaryThread();
        if (!matchingShiftDoubleClickTarget(session, event, rawSlot)) {
            session.clearShiftDoubleClick();
            return;
        }
        long now = System.nanoTime();
        if (session.completesShiftDoubleClick(rawSlot, now)) {
            session.clearShiftDoubleClick();
            bulkMoveMatchingReservations(session, event, rawSlot);
            return;
        }
        if (mayArm) {
            session.armShiftDoubleClick(rawSlot, now);
        } else {
            session.clearShiftDoubleClick();
        }
    }

    private boolean matchingShiftDoubleClickTarget(
            Session session,
            InventoryClickEvent event,
            int rawSlot
    ) {
        Integer heldSource = session.cursorSourceSlot();
        Reservation held = heldSource == null
                ? null
                : session.reservationsBySource().get(heldSource);
        if (held == null || !isControlItem(session.player().getItemOnCursor())) {
            return false;
        }
        if (rawSlot >= 0 && rawSlot < INVENTORY_SIZE) {
            Reservation target = reservationAt(session, rawSlot);
            return target != null
                    && target.sourceSlot() != held.sourceSlot()
                    && similarForBulkMove(target.snapshot(), held.snapshot());
        }
        return event.getClickedInventory() instanceof PlayerInventory
                && event.getSlot() >= 0
                && event.getSlot() < 36
                && event.getSlot() != held.sourceSlot()
                && matchesHeldReservation(session, event.getSlot());
    }

    private void bulkMoveMatchingReservations(
            Session session,
            InventoryClickEvent event,
            int rawSlot
    ) {
        requirePrimaryThread();
        Reservation held = session.cursorSourceSlot() == null
                ? null
                : session.reservationsBySource().get(session.cursorSourceSlot());
        if (held != null && !isControlItem(session.player().getItemOnCursor())) {
            discardCursorReservation(session);
            refresh(session);
            return;
        }
        ItemStack reference = held == null ? null : held.snapshot();
        if (reference == null && rawSlot >= 0 && rawSlot < INVENTORY_SIZE) {
            Reservation clicked = reservationAt(session, rawSlot);
            reference = clicked == null ? null : clicked.snapshot();
        } else if (reference == null
                && event.getClickedInventory() instanceof PlayerInventory
                && event.getSlot() >= 0 && event.getSlot() < 36) {
            ItemStack clicked = session.player().getInventory().getItem(event.getSlot());
            reference = empty(clicked) ? null : clicked.clone();
        }
        if (reference == null) {
            return;
        }

        if (rawSlot >= 0 && rawSlot < INVENTORY_SIZE) {
            ItemStack finalReference = reference;
            session.reservationsBySource().entrySet().removeIf(entry ->
                    similarForBulkMove(entry.getValue().snapshot(), finalReference));
            session.cursorSourceSlot(null);
            if (isControlItem(session.player().getItemOnCursor())) {
                session.player().setItemOnCursor(null);
            }
            refresh(session);
            return;
        }

        if (!(event.getClickedInventory() instanceof PlayerInventory)) {
            return;
        }
        if (held != null && held.displaySlot() < 0) {
            int displaySlot = firstFreeDisplaySlot(session);
            if (displaySlot < 0) {
                return;
            }
            session.reservationsBySource().put(
                    held.sourceSlot(), held.withDisplaySlot(displaySlot));
            session.cursorSourceSlot(null);
            if (isControlItem(session.player().getItemOnCursor())) {
                session.player().setItemOnCursor(null);
            }
        }
        for (int sourceSlot = 0; sourceSlot < 36; sourceSlot++) {
            if (session.reservationsBySource().containsKey(sourceSlot)) {
                continue;
            }
            ItemStack candidate = session.player().getInventory().getItem(sourceSlot);
            if (!similarForBulkMove(candidate, reference)) {
                continue;
            }
            int displaySlot = firstFreeDisplaySlot(session);
            if (displaySlot < 0
                    || !reserveSource(session, sourceSlot, displaySlot, false)) {
                break;
            }
        }
        refresh(session);
    }

    private boolean matchesHeldReservation(Session session, int sourceSlot) {
        Reservation held = session.reservationsBySource().get(
                session.cursorSourceSlot());
        return held != null && similarForBulkMove(
                session.player().getInventory().getItem(sourceSlot),
                held.snapshot());
    }

    private boolean similarForBulkMove(ItemStack candidate, ItemStack reference) {
        if (empty(candidate) || empty(reference)) {
            return false;
        }
        try {
            return candidate.isSimilar(reference);
        } catch (RuntimeException exception) {
            return false;
        }
    }

    private int firstFreeDisplaySlot(Session session) {
        for (int slot = 0; slot < INVENTORY_SIZE; slot++) {
            if (reservationAt(session, slot) == null) {
                return slot;
            }
        }
        return -1;
    }

    private void invalidItem(Session session) {
        message(session.player(), config.invalidItemMessage(), Map.of());
        sound(session.player(), config.failureSound());
    }

    private void pickUpDisplayReservation(Session session, int displaySlot) {
        requirePrimaryThread();
        if (session.cursorSourceSlot() != null || !empty(session.player().getItemOnCursor())) {
            return;
        }
        Reservation reservation = reservationAt(session, displaySlot);
        if (reservation == null) {
            return;
        }
        ItemStack cursor = cursorClone(reservation.snapshot());
        session.player().setItemOnCursor(cursor);
        session.reservationsBySource().put(
                reservation.sourceSlot(), reservation.withDisplaySlot(-1));
        session.cursorSourceSlot(reservation.sourceSlot());
        refresh(session);
    }

    private void placeCursorReservation(Session session, int displaySlot) {
        requirePrimaryThread();
        Integer heldSource = session.cursorSourceSlot();
        if (heldSource == null || displaySlot < 0 || displaySlot >= INVENTORY_SIZE
                || !isControlItem(session.player().getItemOnCursor())) {
            return;
        }
        Reservation held = session.reservationsBySource().get(heldSource);
        if (held == null || held.displaySlot() >= 0) {
            discardCursorReservation(session);
            return;
        }
        Reservation displaced = reservationAt(session, displaySlot);
        ItemStack nextCursor = displaced == null
                ? null
                : cursorClone(displaced.snapshot());
        session.player().setItemOnCursor(nextCursor);
        session.reservationsBySource().put(
                heldSource, held.withDisplaySlot(displaySlot));
        if (displaced == null) {
            session.cursorSourceSlot(null);
        } else {
            session.reservationsBySource().put(
                    displaced.sourceSlot(), displaced.withDisplaySlot(-1));
            session.cursorSourceSlot(displaced.sourceSlot());
        }
        refresh(session);
    }

    private void returnCursorReservation(Session session) {
        requirePrimaryThread();
        Integer sourceSlot = session.cursorSourceSlot();
        if (sourceSlot == null) {
            return;
        }
        if (!isControlItem(session.player().getItemOnCursor())) {
            return;
        }
        session.player().setItemOnCursor(null);
        session.reservationsBySource().remove(sourceSlot);
        session.cursorSourceSlot(null);
        refresh(session);
    }

    private void discardCursorReservation(Session session) {
        Integer sourceSlot = session.cursorSourceSlot();
        if (sourceSlot == null) {
            return;
        }
        session.reservationsBySource().remove(sourceSlot);
        session.cursorSourceSlot(null);
        if (isControlItem(session.player().getItemOnCursor())) {
            session.player().setItemOnCursor(null);
        }
    }

    private Reservation reservationAt(Session session, int displaySlot) {
        return session.reservationsBySource().values().stream()
                .filter(reservation -> reservation.displaySlot() == displaySlot)
                .findFirst()
                .orElse(null);
    }

    private ItemStack cursorClone(ItemStack source) {
        ItemStack clone = source.clone();
        clone.editMeta(meta -> meta.getPersistentDataContainer().set(
                controlKey, PersistentDataType.BYTE, (byte) 1));
        return clone;
    }

    private void refresh(Session session) {
        requirePrimaryThread();
        for (int slot = 0; slot < INVENTORY_SIZE; slot++) {
            session.inventory().setItem(slot, null);
        }
        List<Reservation> ordered = ordered(session);
        for (Reservation reservation : ordered) {
            if (reservation.displaySlot() >= 0) {
                session.inventory().setItem(
                        reservation.displaySlot(), reservation.snapshot().clone());
            }
        }
        publishClientReservationView(session);
        session.player().updateInventory();
    }

    private List<ItemStack> nativeTopItems(Session session) {
        List<ItemStack> items = new ArrayList<>();
        for (ItemStack stack : session.inventory().getStorageContents()) {
            if (!empty(stack)) {
                items.add(stack.clone());
            }
        }
        return items;
    }

    private void submitNativeAfterPlayerClose(Session session) {
        requirePrimaryThread();
        if (session.phase() != SessionPhase.CLOSING) {
            return;
        }
        if (!returnParkedCursor(session)) {
            return;
        }
        List<ItemStack> selected = nativeTopItems(session);
        List<ItemStack> combined = combinedNativeContents(
                session.player().getInventory(), selected);
        ItemStack cursor = session.player().getItemOnCursor();
        boolean cursorHeld = !empty(cursor);
        boolean baselinePresent =
                isItemMultisetSubset(session.baseline().items(), combined);
        // Deliberately NOT fitsNativeStorage(combined). That asks whether
        // everything could be handed back at once, which only matters if the
        // sale aborts. On success the selected stacks are escrowed and only the
        // rest remains, so a player who fills all 36 slots, moves them into the
        // menu and then picks one item off the ground was refused a sale that
        // was perfectly valid. What actually has to fit is the rejected items,
        // and returnNativeItems below already fails closed when they do not.
        if (cursorHeld || !baselinePresent) {
            // Name the failing condition. "Boundary mismatch" alone gives an
            // operator nothing to act on, and the three causes are unrelated:
            // a held cursor, missing baseline items, or contents that no longer
            // canonicalise back into 36 storage slots.
            plugin.getLogger().severe(
                    "SECURITY: native /sell inventory boundary mismatch for "
                            + session.playerId()
                            + "; cursor=" + (cursorHeld
                            ? cursor.getType() + "x" + cursor.getAmount()
                            : "empty")
                            + " baselinePresent=" + baselinePresent
                            + " baselineStacks=" + session.baseline().items().size()
                            + " selectedStacks=" + selected.size()
                            + " combinedStacks=" + combined.size()
                            + "; the durable baseline was restored.");
            restoreOpenNativeSession(
                    session, "INVENTORY_BOUNDARY_MISMATCH", true, true);
            return;
        }

        List<ItemStack> sellable = new ArrayList<>();
        List<ItemStack> rejected = new ArrayList<>();
        List<ItemStack> returnedShulkers = new ArrayList<>();
        List<String> rejectionReasons = new ArrayList<>();
        List<ItemStack> expiredStacksDestroyed = new ArrayList<>();
        for (ItemStack stack : selected) {
            if (shulkerTransfer.isShulker(stack)) {
                splitShulkerSelection(
                        session,
                        stack,
                        sellable,
                        returnedShulkers,
                        rejected,
                        rejectionReasons,
                        expiredStacksDestroyed);
                continue;
            }
            /*
             * Timed Keyshop gear that has run out is destroyed here rather than
             * sold or returned. It would otherwise pass eligibility - the
             * signature stays valid past the expiry - and pay out the plain
             * material price, which is exactly what buying a 24-hour item is
             * not supposed to be able to do once the day is up.
             */
            if (expiredGear.expired(stack)) {
                expiredStacksDestroyed.add(stack);
                continue;
            }
            SellEligibilityPolicy.Result verdict =
                    eligibility.evaluate(stack, session.prices());
            if (verdict.sellable()) {
                sellable.add(stack);
            } else {
                rejected.add(stack);
                // "That item cannot be sold" alone tells an operator nothing.
                // Record which of the four gates refused it, bounded so a full
                // chest of refusals cannot flood the log.
                if (rejectionReasons.size() < 10) {
                    rejectionReasons.add(
                            stack.getType() + "=" + verdict.failureCode());
                }
            }
        }
        if (!rejected.isEmpty()) {
            plugin.getLogger().info(
                    "/sell refused " + rejected.size() + " of " + selected.size()
                            + " stacks for " + session.player().getName()
                            + ": " + String.join(", ", rejectionReasons)
                            + (rejected.size() > rejectionReasons.size()
                            ? ", ..." : ""));
        }
        List<ItemStack> returned = new ArrayList<>(rejected.size() + returnedShulkers.size());
        returned.addAll(rejected);
        returned.addAll(returnedShulkers);
        List<ItemStack> canonical;
        try {
            canonical = canonicalNativeStacks(sellable);
        } catch (RuntimeException exception) {
            restoreOpenNativeSession(
                    session, "NATIVE_CANONICALIZATION_FAILED", true, true);
            return;
        }
        if (canonical.isEmpty()) {
            session.inventory().clear();
            if (!returnNativeItems(session.player().getInventory(), returned)) {
                restoreOpenNativeSession(
                        session,
                        "REJECTED_ITEM_RETURN_FAILED",
                        true,
                        true,
                        combined);
                return;
            }
            announceExpiredNativeStacks(session.player(), expiredStacksDestroyed);
            message(
                    session.player(),
                    rejected.isEmpty()
                            ? config.emptyMessage()
                            : config.invalidItemMessage(),
                    Map.of());
            sound(session.player(), config.failureSound());
            restoreOpenNativeSession(
                    session,
                    "EMPTY_SALE",
                    false,
                    true,
                    combinedNativeContents(
                            session.player().getInventory(), List.of()));
            return;
        }

        SellPreparedSale sale;
        try {
            sale = prepareNativeSale(session, canonical);
            long maximum = moneyModule.config().orElseThrow()
                    .maximumTransaction().cents();
            if (sale.total().cents() > maximum) {
                throw new IllegalArgumentException("Sale exceeds the Money transaction limit.");
            }
        } catch (RuntimeException exception) {
            plugin.getLogger().log(Level.WARNING,
                    "Native /sell prepare rejected for " + session.playerId()
                            + "; selectedStacks=" + selected.size()
                            + " canonicalStacks=" + canonical.size()
                            + " selectedQuantity=" + canonical.stream()
                            .mapToLong(ItemStack::getAmount).sum()
                            + " playerStacks=" + (combined.size() - selected.size())
                            + "; " + exception.getMessage(), exception);
            restoreOpenNativeSession(
                    session, "NATIVE_PREPARE_VALIDATION_FAILED", true, true);
            return;
        }

        SellPersistenceService persistence = moneyModule.sellPersistence().orElse(null);
        if (persistence == null) {
            restoreOpenNativeSession(
                    session, "PERSISTENCE_UNAVAILABLE", true, true);
            return;
        }
        List<ItemStack> projectedPlayerContents = combinedNativeContents(
                session.player().getInventory(), List.of());
        projectedPlayerContents.addAll(returned);
        if (!fitsNativeStorage(projectedPlayerContents)) {
            restoreOpenNativeSession(
                    session, "REJECTED_ITEM_RETURN_FAILED", true, true);
            return;
        }

        session.inventory().clear();
        if (!returnNativeItems(session.player().getInventory(), returned)) {
            restoreOpenNativeSession(
                    session,
                    "REJECTED_ITEM_RETURN_FAILED",
                    true,
                    true,
                    combined);
            return;
        }
        SellInventorySnapshot postInventory;
        try {
            postInventory = SellInventorySnapshot.capture(
                    session.player().getInventory());
        } catch (RuntimeException exception) {
            restoreOpenNativeSession(
                    session,
                    "POST_INVENTORY_CAPTURE_FAILED",
                    true,
                    true,
                    combined);
            return;
        }

        session.phase(SessionPhase.PREPARING);
        session.saleId(sale.saleId());
        playerDataBarriers.add(session.playerId());
        if (session.origin() != EconomyUiOrigin.DIRECT) {
            saleNavigations.put(
                    sale.saleId(),
                    new SellNavigation(
                            session.playerId(), session.origin(), session.returnAction()));
        }
        message(session.player(), config.preparingMessage(), Map.of());
        persistence.prepareNative(
                sale,
                session.sessionId(),
                postInventory.encoded(),
                postInventory.sha256()).whenComplete((result, failure) ->
                onMain(() -> handleNativePrepared(
                        session,
                        sale,
                        result,
                        failure,
                        combined,
                        expiredStacksDestroyed)));
    }

    /**
     * Puts the cursor taken at close back where vanilla would have: the 36
     * tracked storage slots, never the offhand. What does not fit aborts the
     * sale with the leftover counted in the observed rollback, which returns
     * it or drops it at the player's feet. It is never destroyed.
     *
     * @return false when the session was rolled back instead
     */
    private boolean returnParkedCursor(Session session) {
        ItemStack parked = session.takeParkedCursor();
        if (parked == null) {
            return true;
        }
        Collection<ItemStack> leftover;
        try {
            leftover = session.player().getInventory().addItem(parked.clone()).values();
        } catch (RuntimeException exception) {
            plugin.getLogger().log(Level.SEVERE,
                    "Sell could not return the closing cursor of " + session.playerId()
                            + "; rolling the session back with it observed.", exception);
            leftover = List.of(parked);
        }
        if (leftover.stream().allMatch(this::empty)) {
            return true;
        }
        List<ItemStack> observed = combinedNativeContents(
                session.player().getInventory(), nativeTopItems(session));
        leftover.stream().filter(stack -> !empty(stack))
                .forEach(stack -> observed.add(stack.clone()));
        plugin.getLogger().warning(
                "/sell close for " + session.playerId() + " held a cursor stack ("
                        + parked.getType() + "x" + parked.getAmount()
                        + ") that no longer fits the inventory; the session was"
                        + " rolled back and the overflow returned or dropped.");
        restoreOpenNativeSession(session, "CURSOR_RETURN_NO_SPACE", true, true, observed);
        return false;
    }

    private void splitShulkerSelection(
            Session session,
            ItemStack shulker,
            List<ItemStack> sellable,
            List<ItemStack> returnedShulkers,
            List<ItemStack> rejected,
            List<String> rejectionReasons,
            List<ItemStack> expiredStacksDestroyed
    ) {
        try {
            if (!eligibility.hasAllowedName(shulker)) {
                rejected.add(shulker);
                rejectionReasons.add(shulker.getType() + "=CUSTOM_NAME");
                return;
            }
            List<ItemStack> contents = shulkerTransfer.contents(shulker).orElseThrow();
            if (contents.stream().allMatch(this::empty)) {
                if (eligibility.evaluate(shulker, session.prices()).sellable()) {
                    sellable.add(shulker);
                } else {
                    rejected.add(shulker);
                }
                return;
            }
            List<ItemStack> retained = new ArrayList<>(contents);
            List<ShulkerContentSelection> selectedContents = new ArrayList<>();
            List<ItemStack> expired = new ArrayList<>();
            for (int slot = 0; slot < contents.size(); slot++) {
                ItemStack content = contents.get(slot);
                if (empty(content)) {
                    continue;
                }
                if (expiredGear.expired(content)) {
                    expired.add(content);
                    retained.set(slot, null);
                    continue;
                }
                SellEligibilityPolicy.Result verdict =
                        eligibility.evaluate(content, session.prices());
                if (verdict.sellable()) {
                    selectedContents.add(new ShulkerContentSelection(slot, content));
                    retained.set(slot, null);
                } else if (rejectionReasons.size() < 10) {
                    rejectionReasons.add(
                            "inside " + shulker.getType() + ":"
                                    + content.getType() + "=" + verdict.failureCode());
                }
            }

            // A filled box remains intact when none of its contents can sell.
            if (selectedContents.isEmpty()) {
                rejected.add(shulker);
                if (rejectionReasons.size() < 10) {
                    rejectionReasons.add(shulker.getType() + "=NO_SELLABLE_CONTENTS");
                }
                return;
            }

            UUID groupId = UUID.randomUUID();
            List<ItemStack> escrow = new ArrayList<>();
            for (ShulkerContentSelection selection : selectedContents) {
                escrow.add(shulkerTransfer.escrowContent(
                        selection.item(),
                        session.sessionId(),
                        groupId,
                        selection.slot()));
            }
            ItemStack remainder = shulkerTransfer.remainder(
                    shulker, retained, session.sessionId(), groupId);
            sellable.addAll(escrow);
            returnedShulkers.add(remainder);
            expiredStacksDestroyed.addAll(expired);
        } catch (RuntimeException | LinkageError exception) {
            rejected.add(shulker);
            if (rejectionReasons.size() < 10) {
                rejectionReasons.add(shulker.getType() + "=UNSAFE_SHULKER_DATA");
            }
        }
    }

    private SellPreparedSale prepareNativeSale(
            Session session,
            List<ItemStack> stacks
    ) {
        if (stacks.isEmpty() || stacks.size() > SellPreparedSale.MAXIMUM_NATIVE_ITEMS) {
            throw new IllegalArgumentException("Native sell stack count is outside its bound.");
        }
        List<SellPreparedItem> items = new ArrayList<>(stacks.size());
        long aggregateBytes = 0L;
        for (int ordinal = 0; ordinal < stacks.size(); ordinal++) {
            ItemStack stack = stacks.get(ordinal);
            byte[] bytes = stack.serializeAsBytes();
            aggregateBytes = Math.addExact(aggregateBytes, bytes.length);
            if (bytes.length == 0
                    || bytes.length > SellPreparedItem.MAXIMUM_SERIALIZED_BYTES
                    || aggregateBytes > SellPreparedSale.MAXIMUM_AGGREGATE_BYTES) {
                throw new IllegalArgumentException("Native sell serialization exceeds its bound.");
            }
            MoneyAmount unit = session.prices().unitPrice(stack.getType());
            MoneyAmount line = session.prices().stackValue(
                    stack.getType(), stack.getAmount());
            items.add(new SellPreparedItem(
                    ordinal,
                    ordinal,
                    SellPreparedItem.NO_PLAYER_SOURCE_SLOT,
                    stack.getType(),
                    stack.getAmount(),
                    bytes,
                    SellPayloadCodec.sha256(bytes),
                    unit,
                    line));
        }
        return new SellPreparedSale(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                session.playerId(),
                session.prices().fingerprint(),
                items);
    }

    private void handleNativePrepared(
            Session session,
            SellPreparedSale sale,
            SellStorageResult result,
            Throwable failure,
            List<ItemStack> preClearObserved,
            List<ItemStack> expiredStacksDestroyed
    ) {
        requirePrimaryThread();
        if (failure != null || result == null
                || result.status() == SellStorageStatus.COMMIT_OUTCOME_UNKNOWN) {
            sessions.remove(session.playerId(), session);
            saleNavigations.remove(sale.saleId());
            recoverPlayer(session.player(), 0);
            return;
        }
        if (!result.accepted()) {
            restoreOpenNativeSession(
                    session,
                    "NATIVE_PREPARE_REJECTED",
                    true,
                    true,
                    preClearObserved);
            return;
        }
        if (!session.player().isOnline()
                || sessions.get(session.playerId()) != session
                || session.phase() != SessionPhase.PREPARING) {
            sessions.remove(session.playerId(), session);
            recoverPlayer(session.player(), 0);
            return;
        }
        announceExpiredNativeStacks(session.player(), expiredStacksDestroyed);
        nativeSessionBySale.put(
                sale.saleId(), new NativeSaleLink(session.sessionId(), session.playerId()));
        sessions.remove(session.playerId(), session);
        persistNativeEscrowedMarker(session.player(), sale);
    }

    private void persistNativeEscrowedMarker(Player player, SellPreparedSale sale) {
        requirePrimaryThread();
        try {
            setRecoveryMarker(player, sale, "ESCROWED");
            player.saveData();
        } catch (RuntimeException exception) {
            holdNativeSale(sale.saleId(), "NATIVE_PLAYERDATA_SAVE_FAILURE");
            deferForReconnect(
                    player, sale.saleId(), "NATIVE_PLAYERDATA_SAVE_FAILURE", exception);
            return;
        }
        verifyPlayerData(player, sale.saleId(), sale.itemManifestSha256(), "ESCROWED", verified -> {
            if (!verified.verified()) {
                deferForReconnect(player, sale.saleId(), verified.failureCode(), null);
                return;
            }
            transition(
                    sale.saleId(),
                    SellSagaState.PREPARED,
                    SellSagaState.ESCROWED,
                    recoveryProof(sale, "ESCROWED"),
                    "").whenComplete((transitioned, failure) -> onMain(() -> {
                        if (failure != null || transitioned == null || !transitioned.accepted()) {
                            deferForReconnect(
                                    player, sale.saleId(),
                                    "NATIVE_ESCROW_TRANSITION_UNCERTAIN", failure);
                            return;
                        }
                        settle(sale.saleId(), sale.playerId());
                    }));
        });
    }

    private void holdNativeSale(UUID saleId, String failureCode) {
        SellPersistenceService persistence = moneyModule.sellPersistence().orElse(null);
        if (persistence == null) {
            return;
        }
        persistence.sale(saleId).thenAccept(optional -> optional.ifPresent(saga -> {
            if (!saga.state().terminal()) {
                persistence.transition(
                        saleId,
                        saga.state(),
                        SellSagaState.MANUAL_HOLD,
                        null,
                        failureCode);
            }
        }));
        // A held sale is finished as far as this process is concerned; leaving
        // its link cached kept reloadBusy() true until the next restart.
        NativeSaleLink link = nativeSessionBySale.remove(saleId);
        if (link != null) {
            persistence.transitionNativeSession(
                    link.sessionId(),
                    NativeSellSessionState.PREPARED,
                    NativeSellSessionState.MANUAL_HOLD,
                    failureCode);
            return;
        }
        persistence.nativeSessionForSale(saleId).thenAccept(optional -> optional.ifPresent(session -> {
            if (session.state() == NativeSellSessionState.PREPARED) {
                persistence.transitionNativeSession(
                        session.sessionId(),
                        NativeSellSessionState.PREPARED,
                        NativeSellSessionState.MANUAL_HOLD,
                        failureCode);
            }
        }));
    }

    private void restoreOpenNativeSession(
            Session session,
            String failureCode,
            boolean invalidFeedback,
            boolean navigate
    ) {
        restoreOpenNativeSession(
                session, failureCode, invalidFeedback, navigate, null);
    }

    private void restoreOpenNativeSession(
            Session session,
            String failureCode,
            boolean invalidFeedback,
            boolean navigate,
            List<ItemStack> preservedObserved
    ) {
        requirePrimaryThread();
        // A cursor parked by a PLAYER close is real and exists nowhere else:
        // taken once here, it is part of whatever this rollback observes.
        ItemStack parkedCursor = session.takeParkedCursor();
        List<ItemStack> current;
        try {
            current = preservedObserved == null
                    ? combinedNativeContents(
                            session.player().getInventory(), nativeTopItems(session))
                    : preservedObserved.stream()
                            .filter(stack -> !empty(stack))
                            .map(ItemStack::clone)
                            .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
            ItemStack cursor = session.player().getItemOnCursor();
            if (!empty(cursor)) {
                current.add(cursor.clone());
            }
            if (!empty(parkedCursor)) {
                current.add(parkedCursor.clone());
            }
        } catch (RuntimeException exception) {
            plugin.getLogger().log(
                    Level.SEVERE,
                    "Sell rollback could not observe the inventory of "
                            + session.playerId() + ".",
                    exception);
            current = null;
        }
        List<ItemStack> observed = current;
        if (current != null) {
            try {
                observed = withoutShulkerRemainders(current, session.sessionId());
            } catch (RuntimeException exception) {
                plugin.getLogger().log(
                        Level.SEVERE,
                        "Sell shulker rollback marker could not be decoded for "
                                + session.playerId()
                                + "; rolling back the raw observed items instead.",
                        exception);
                // Every entry is a real item that exists right now, so handing
                // them back can never create anything.
                observed = current;
            }
        }
        if (observed == null) {
            // Nothing could be observed, so nothing may be restored or
            // overwritten: the player's own slots and cursor stay as they are
            // and only the chest contents are handed back.
            plugin.getLogger().severe(
                    "SECURITY: native /sell rollback (" + failureCode + ") for "
                            + session.playerId() + " left the player slots untouched"
                            + " instead of restoring an unobservable baseline.");
            List<ItemStack> top;
            try {
                top = new ArrayList<>(nativeTopItems(session));
            } catch (RuntimeException unreadable) {
                top = new ArrayList<>();
            }
            if (!empty(parkedCursor)) {
                top.add(parkedCursor);
            }
            session.inventory().clear();
            returnOrDropNativeItems(session.player(), top);
        } else {
            boolean cursorEmpty = empty(session.player().getItemOnCursor());
            session.inventory().clear();
            if (!cursorEmpty
                    || !restoreBaselineWithExtras(
                    session.player().getInventory(), session.baseline(), observed, true)) {
                // Never baseline.restore() here: that rewrites every journaled
                // item, including ones that left the observable area, which
                // duplicates them. Only what was observed goes back.
                restoreObservedOnly(
                        session.player(), session.baseline(), observed, failureCode);
            }
            if (!empty(session.player().getItemOnCursor())) {
                session.player().setItemOnCursor(null);
            }
        }
        completeOpenNativeRollback(session, failureCode, invalidFeedback, navigate);
    }

    /**
     * Rolls an open session back into a death that drops the inventory.
     *
     * <p>Paper builds the death drops from the inventory before
     * PlayerDeathEvent fires and clears the inventory after it. The ordinary
     * rollback runs at MONITOR, between the two, so everything it put back
     * (the Sell chest contents and any cursor) was wiped with nothing dropped
     * for it. Here the player's own slots are left exactly as captured, since
     * they already are the drops, and every item that exists only in this
     * session is added to the drops instead. Nothing is recreated from the
     * baseline, so nothing can be duplicated.
     */
    private void abortOpenNativeSessionIntoDrops(Session session, List<ItemStack> drops) {
        requirePrimaryThread();
        List<ItemStack> handedOver = new ArrayList<>();
        try {
            handedOver.addAll(nativeTopItems(session));
        } catch (RuntimeException exception) {
            plugin.getLogger().log(Level.SEVERE,
                    "SECURITY: the Sell chest of " + session.playerId()
                            + " could not be read at death; its contents are not dropped.",
                    exception);
        }
        ItemStack parked = session.takeParkedCursor();
        if (!empty(parked)) {
            handedOver.add(parked);
        }
        ItemStack cursor = session.player().getItemOnCursor();
        if (!empty(cursor)) {
            handedOver.add(cursor.clone());
            session.player().setItemOnCursor(null);
        }
        session.inventory().clear();
        for (ItemStack stack : handedOver) {
            drops.add(stack.clone());
        }
        completeOpenNativeRollback(session, "PLAYER_DIED", false, false);
    }

    private void completeOpenNativeRollback(
            Session session,
            String failureCode,
            boolean invalidFeedback,
            boolean navigate
    ) {
        clearRecoveryMarker(session.player());
        session.player().saveData();
        session.phase(SessionPhase.CLOSED);
        sessions.remove(session.playerId(), session);
        playerDataBarriers.add(session.playerId());
        SellPersistenceService persistence = moneyModule.sellPersistence().orElse(null);
        if (persistence == null) {
            unavailable(session.player());
            return;
        }
        persistence.transitionNativeSession(
                session.sessionId(),
                NativeSellSessionState.OPEN,
                NativeSellSessionState.RESTORED,
                failureCode).whenComplete((result, failure) -> onMain(() -> {
                    if (failure == null && result != null && result.accepted()) {
                        playerDataBarriers.remove(session.playerId());
                    }
                    if (invalidFeedback) {
                        message(session.player(), config.invalidItemMessage(), Map.of());
                        sound(session.player(), config.failureSound());
                    }
                    if (navigate) {
                        finishNavigation(session);
                    }
                }));
    }

    /**
     * Rollback that can never create an item.
     *
     * <p>Used whenever the journaled baseline is not wholly present in what the
     * rollback can observe. Rewriting the whole baseline then would recreate
     * every missing item while the original still exists wherever it went (an
     * offhand swap, a bundle, a route nobody has thought of yet): a
     * duplication. Instead each baseline slot is refilled only from observed
     * items, and every observed item left over is handed back or dropped at the
     * player's feet. A baseline item that was not observed is not recreated.
     */
    private void restoreObservedOnly(
            Player player,
            SellInventorySnapshot baseline,
            List<ItemStack> observed,
            String failureCode
    ) {
        RollbackLayout layout;
        try {
            layout = observedRollbackLayout(baseline.slotItems(), observed);
        } catch (RuntimeException exception) {
            plugin.getLogger().log(
                    Level.SEVERE,
                    "Sell baseline layout was unreadable for " + player.getUniqueId()
                            + "; returning the observed items without a layout.",
                    exception);
            List<ItemStack> copies = new ArrayList<>();
            for (ItemStack stack : observed) {
                if (!empty(stack)) {
                    copies.add(stack.clone());
                }
            }
            layout = new RollbackLayout(
                    new ItemStack[SellInventorySnapshot.SLOT_COUNT], copies, -1L);
        }
        if (layout.missingBaselineItems() != 0L) {
            plugin.getLogger().severe(
                    "SECURITY: native /sell rollback (" + failureCode + ") for "
                            + player.getUniqueId() + " could not observe "
                            + (layout.missingBaselineItems() < 0L
                            ? "the baseline layout"
                            : layout.missingBaselineItems() + " baseline item(s)")
                            + "; only observed items were put back.");
        }
        PlayerInventory inventory = player.getInventory();
        ItemStack[] slots = layout.slots();
        for (int slot = 0; slot < SellInventorySnapshot.SLOT_COUNT; slot++) {
            inventory.setItem(slot, slots[slot]);
        }
        returnOrDropNativeItems(player, layout.leftovers());
    }

    /**
     * Refills the journaled baseline slots from observed items only.
     *
     * @param baselineSlots exactly 36 journaled slots, {@code null} for empty
     * @param observed every item that really exists; not modified
     * @return the 36-slot layout, the observed items no baseline slot claimed,
     *         and how many baseline items could not be found
     */
    static RollbackLayout observedRollbackLayout(
            List<ItemStack> baselineSlots,
            List<ItemStack> observed
    ) {
        if (baselineSlots.size() != SellInventorySnapshot.SLOT_COUNT) {
            throw new IllegalArgumentException("Baseline layout must contain 36 slots.");
        }
        List<ItemStack> pool = new ArrayList<>();
        for (ItemStack stack : observed) {
            if (!emptyStatic(stack)) {
                pool.add(stack.clone());
            }
        }
        ItemStack[] slots = new ItemStack[SellInventorySnapshot.SLOT_COUNT];
        long missing = 0L;
        for (int slot = 0; slot < slots.length; slot++) {
            ItemStack wanted = baselineSlots.get(slot);
            if (emptyStatic(wanted)) {
                continue;
            }
            int needed = wanted.getAmount();
            int taken = 0;
            for (int index = 0; index < pool.size() && taken < needed; index++) {
                ItemStack candidate = pool.get(index);
                if (!wanted.isSimilar(candidate)) {
                    continue;
                }
                int used = Math.min(needed - taken, candidate.getAmount());
                taken += used;
                candidate.setAmount(candidate.getAmount() - used);
                if (candidate.getAmount() == 0) {
                    pool.remove(index--);
                }
            }
            missing += needed - taken;
            if (taken > 0) {
                ItemStack placed = wanted.clone();
                placed.setAmount(taken);
                slots[slot] = placed;
            }
        }
        return new RollbackLayout(slots, List.copyOf(pool), missing);
    }

    record RollbackLayout(
            ItemStack[] slots,
            List<ItemStack> leftovers,
            long missingBaselineItems
    ) {
    }

    private void announceExpiredNativeStacks(
            Player player,
            List<ItemStack> expiredStacksDestroyed
    ) {
        if (expiredStacksDestroyed.isEmpty()) {
            return;
        }
        plugin.getLogger().info(
                "/sell destroyed " + expiredStacksDestroyed.size()
                        + " expired timed Keyshop stack(s) for "
                        + player.getName() + ".");
        expiredGear.announce(player, expiredStacksDestroyed);
    }

    /**
     * Gives items back, dropping whatever will not fit at the player's feet.
     *
     * <p>Used only on the abort path, where the alternative is destroying them.
     * A dropped item can be picked back up; one overwritten by a baseline
     * restore is gone.
     */
    private void returnOrDropNativeItems(Player player, List<ItemStack> items) {
        for (ItemStack item : items) {
            if (empty(item)) {
                continue;
            }
            for (ItemStack leftover
                    : player.getInventory().addItem(item.clone()).values()) {
                if (!empty(leftover)) {
                    player.getWorld().dropItemNaturally(
                            player.getLocation(), leftover);
                }
            }
        }
    }

    private boolean returnNativeItems(
            PlayerInventory inventory,
            List<ItemStack> items
    ) {
        for (ItemStack item : items) {
            if (!inventory.addItem(item.clone()).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    private List<ItemStack> combinedNativeContents(
            PlayerInventory inventory,
            List<ItemStack> top
    ) {
        List<ItemStack> combined = new ArrayList<>();
        for (int slot = 0; slot < SellInventorySnapshot.SLOT_COUNT; slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (!empty(stack)) {
                combined.add(stack.clone());
            }
        }
        top.forEach(stack -> combined.add(stack.clone()));
        return combined;
    }

    private List<ItemStack> withoutShulkerRemainders(
            List<ItemStack> contents,
            UUID nativeSessionId
    ) {
        List<ItemStack> filtered = new ArrayList<>(contents.size());
        for (ItemStack item : contents) {
            Optional<SellShulkerTransfer.Marker> marker =
                    shulkerTransfer.remainderMarker(item);
            if (marker.isPresent()
                    && marker.orElseThrow().sessionId().equals(nativeSessionId)) {
                continue;
            }
            filtered.add(item.clone());
        }
        return filtered;
    }

    private boolean stripShulkerRemainderMarkers(
            PlayerInventory inventory,
            UUID nativeSessionId,
            boolean allSessions
    ) {
        try {
            Map<Integer, ItemStack> replacements = new HashMap<>();
            for (int slot = 0; slot < SellInventorySnapshot.SLOT_COUNT; slot++) {
                ItemStack item = inventory.getItem(slot);
                if (empty(item)) {
                    continue;
                }
                Optional<SellShulkerTransfer.Marker> marker =
                        shulkerTransfer.remainderMarker(item);
                if (marker.isPresent()
                        && (allSessions || marker.orElseThrow().sessionId()
                        .equals(nativeSessionId))) {
                    replacements.put(slot, shulkerTransfer.stripRemainderMarker(item));
                }
            }
            replacements.forEach(inventory::setItem);
            return true;
        } catch (RuntimeException | LinkageError exception) {
            plugin.getLogger().log(
                    Level.SEVERE,
                    "Sell shulker completion marker could not be removed.",
                    exception);
            return false;
        }
    }

    private boolean addToNativeStorage(ItemStack[] slots, ItemStack source) {
        if (empty(source)) {
            return true;
        }
        int remaining = source.getAmount();
        for (ItemStack target : slots) {
            if (remaining == 0 || empty(target) || !target.isSimilar(source)) {
                continue;
            }
            int capacity = Math.max(0, target.getMaxStackSize() - target.getAmount());
            int moved = Math.min(capacity, remaining);
            target.setAmount(target.getAmount() + moved);
            remaining -= moved;
        }
        for (int slot = 0; slot < slots.length && remaining > 0; slot++) {
            if (!empty(slots[slot])) {
                continue;
            }
            ItemStack inserted = source.clone();
            int moved = Math.min(inserted.getMaxStackSize(), remaining);
            inserted.setAmount(moved);
            slots[slot] = inserted;
            remaining -= moved;
        }
        return remaining == 0;
    }

    static boolean sameItemMultiset(List<ItemStack> left, List<ItemStack> right) {
        List<ItemStack> remaining = new ArrayList<>();
        for (ItemStack stack : right) {
            if (!emptyStatic(stack)) {
                remaining.add(stack.clone());
            }
        }
        for (ItemStack wanted : left) {
            int amount = wanted.getAmount();
            for (int index = 0; index < remaining.size() && amount > 0; index++) {
                ItemStack candidate = remaining.get(index);
                if (!wanted.isSimilar(candidate)) {
                    continue;
                }
                int used = Math.min(amount, candidate.getAmount());
                amount -= used;
                candidate.setAmount(candidate.getAmount() - used);
                if (candidate.getAmount() == 0) {
                    remaining.remove(index--);
                }
            }
            if (amount != 0) {
                return false;
            }
        }
        return remaining.isEmpty();
    }

    static List<ItemStack> canonicalNativeStacks(List<ItemStack> source) {
        List<ItemStack> result = new ArrayList<>();
        for (ItemStack original : source) {
            if (emptyStatic(original)) {
                continue;
            }
            int remaining = original.getAmount();
            for (ItemStack target : result) {
                if (remaining == 0 || !target.isSimilar(original)) {
                    continue;
                }
                int capacity = Math.max(0, target.getMaxStackSize() - target.getAmount());
                int moved = Math.min(capacity, remaining);
                target.setAmount(target.getAmount() + moved);
                remaining -= moved;
            }
            while (remaining > 0) {
                ItemStack chunk = original.clone();
                int moved = Math.min(chunk.getMaxStackSize(), remaining);
                chunk.setAmount(moved);
                result.add(chunk);
                remaining -= moved;
            }
        }
        return List.copyOf(result);
    }

    static boolean fitsNativeStorage(List<ItemStack> contents) {
        try {
            return canonicalNativeStacks(contents).size()
                    <= SellInventorySnapshot.SLOT_COUNT;
        } catch (RuntimeException exception) {
            return false;
        }
    }

    static List<ItemStack> unmatchedNativeExtras(
            List<ItemStack> current,
            List<ItemStack> baseline
    ) {
        List<ItemStack> remaining = new ArrayList<>();
        for (ItemStack stack : current) {
            if (!emptyStatic(stack)) {
                remaining.add(stack.clone());
            }
        }
        for (ItemStack wanted : baseline) {
            int amount = wanted.getAmount();
            for (int index = 0; index < remaining.size() && amount > 0; index++) {
                ItemStack candidate = remaining.get(index);
                if (!wanted.isSimilar(candidate)) {
                    continue;
                }
                int used = Math.min(amount, candidate.getAmount());
                amount -= used;
                candidate.setAmount(candidate.getAmount() - used);
                if (candidate.getAmount() == 0) {
                    remaining.remove(index--);
                }
            }
        }
        return canonicalNativeStacks(remaining);
    }

    private boolean restoreBaselineWithExtras(
            PlayerInventory inventory,
            SellInventorySnapshot baseline,
            List<ItemStack> observed,
            boolean requireCompleteBaseline
    ) {
        if (requireCompleteBaseline
                && !isItemMultisetSubset(baseline.items(), observed)) {
            return false;
        }
        List<ItemStack> extras;
        try {
            extras = unmatchedNativeExtras(observed, baseline.items());
            List<ItemStack> restored = new ArrayList<>(baseline.items());
            restored.addAll(extras);
            if (!fitsNativeStorage(restored)) {
                return false;
            }
        } catch (RuntimeException exception) {
            return false;
        }
        baseline.restore(inventory);
        if (!returnNativeItems(inventory, extras)) {
            baseline.restore(inventory);
            return false;
        }
        return true;
    }

    private static boolean emptyStatic(ItemStack stack) {
        return stack == null || stack.getType() == Material.AIR;
    }

    private void submitAfterPlayerClose(Session session) {
        requirePrimaryThread();
        if (session.phase() != SessionPhase.RESERVING) {
            return;
        }
        if (!empty(session.player().getItemOnCursor())) {
            closeUncommittedSession(session);
            message(session.player(), config.invalidItemMessage(), Map.of());
            sound(session.player(), config.failureSound());
            finishNavigation(session);
            return;
        }
        if (session.reservationsBySource().isEmpty()) {
            closeUncommittedSession(session);
            message(session.player(), config.emptyMessage(), Map.of());
            sound(session.player(), config.failureSound());
            finishNavigation(session);
            return;
        }
        if (moneyModule.config().isEmpty()
                || moneyModule.sellPersistence().isEmpty()) {
            closeUncommittedSession(session);
            unavailable(session.player());
            finishNavigation(session);
            return;
        }
        SellPreparedSale sale;
        try {
            sale = prepareSale(session);
            long maximum = moneyModule.config().orElseThrow()
                    .maximumTransaction()
                    .cents();
            if (sale.total().cents() > maximum) {
                throw new IllegalArgumentException("Sale exceeds the Money transaction limit.");
            }
        } catch (IllegalArgumentException | ArithmeticException exception) {
            closeUncommittedSession(session);
            message(session.player(), config.invalidItemMessage(), Map.of());
            sound(session.player(), config.failureSound());
            finishNavigation(session);
            return;
        }
        session.phase(SessionPhase.PREPARING);
        session.saleId(sale.saleId());
        if (session.origin() != EconomyUiOrigin.DIRECT) {
            saleNavigations.put(
                    sale.saleId(),
                    new SellNavigation(
                            session.playerId(), session.origin(), session.returnAction()));
        }
        playerDataBarriers.add(session.playerId());
        message(session.player(), config.preparingMessage(), Map.of());
        SellPersistenceService persistence = moneyModule.sellPersistence().orElseThrow();
        try {
            Objects.requireNonNull(
                    persistence.prepare(sale),
                    "Sell persistence returned no prepare future.")
                    .whenComplete((result, failure) ->
                            onMain(() -> handlePrepared(
                                    session,
                                    sale,
                                    result,
                                    failure)));
        } catch (RuntimeException exception) {
            closeUncommittedSession(session);
            plugin.getLogger().log(
                    Level.SEVERE,
                    "Sell prepare failed synchronously before durable escrow.",
                    exception);
            unavailable(session.player());
            finishNavigation(session);
        }
    }

    private SellPreparedSale prepareSale(Session session) {
        List<Reservation> ordered = ordered(session);
        List<SellPreparedItem> items = new ArrayList<>(ordered.size());
        for (int ordinal = 0; ordinal < ordered.size(); ordinal++) {
            Reservation reservation = ordered.get(ordinal);
            ItemStack current = session.player().getInventory().getItem(reservation.sourceSlot());
            if (!exactItem(current, reservation.bytes())) {
                throw new IllegalArgumentException("Reserved source item changed.");
            }
            items.add(new SellPreparedItem(
                    ordinal,
                    ordinal,
                    reservation.sourceSlot(),
                    reservation.snapshot().getType(),
                    reservation.snapshot().getAmount(),
                    reservation.bytes(),
                    SellPayloadCodec.sha256(reservation.bytes()),
                    reservation.unitPrice(),
                    reservation.lineTotal()));
        }
        return new SellPreparedSale(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                session.playerId(),
                session.prices().fingerprint(),
                items);
    }

    private void handlePrepared(
            Session session,
            SellPreparedSale sale,
            SellStorageResult result,
            Throwable failure
    ) {
        requirePrimaryThread();
        if (failure != null || result == null || !result.accepted()) {
            closeUncommittedSession(session);
            if (result != null
                    && result.status() == SellStorageStatus.COMMIT_OUTCOME_UNKNOWN) {
                saleNavigations.remove(sale.saleId());
                message(session.player(), config.retainedMessage(), Map.of());
            } else {
                unavailable(session.player());
                finishNavigation(session);
            }
            return;
        }
        if (!accepting
                || !session.player().isOnline()
                || !empty(session.player().getItemOnCursor())
                || sessions.get(session.playerId()) != session
                || session.phase() != SessionPhase.PREPARING) {
            closeUncommittedSession(session);
            saleNavigations.remove(sale.saleId());
            cancelPrepared(sale.saleId());
            return;
        }
        for (SellPreparedItem item : sale.items()) {
            ItemStack current = session.player().getInventory().getItem(item.sourceSlot());
            SellEligibilityPolicy.Result currentEligibility =
                    eligibility.evaluate(current, session.prices());
            if (!exactItem(current, item.itemBytes())
                    || !currentEligibility.sellable()) {
                closeUncommittedSession(session);
                transition(
                        sale.saleId(),
                        SellSagaState.PREPARED,
                        SellSagaState.CANCELLED,
                        sale.itemManifestSha256(),
                        "SOURCE_CHANGED");
                message(session.player(), config.invalidItemMessage(), Map.of());
                finishNavigation(session);
                return;
            }
        }
        escrowOnMain(session, sale);
    }

    private void escrowOnMain(Session session, SellPreparedSale sale) {
        requirePrimaryThread();
        Player player = session.player();
        session.phase(SessionPhase.ESCROWING);
        playerDataBarriers.add(player.getUniqueId());
        try {
            setRecoveryMarker(player, sale, "PLACEHOLDERS");
            for (SellPreparedItem item : sale.items()) {
                player.getInventory().setItem(
                        item.sourceSlot(),
                        placeholder(sale, item.ordinal()));
            }
            player.saveData();
        } catch (RuntimeException exception) {
            sessions.remove(session.playerId(), session);
            saleNavigations.remove(sale.saleId());
            clearClientReservationView(session);
            player.closeInventory();
            transition(
                    sale.saleId(),
                    SellSagaState.PREPARED,
                    SellSagaState.MANUAL_HOLD,
                    sale.itemManifestSha256(),
                    "PLAYERDATA_BARRIER_FAILURE");
            deferForReconnect(
                    player,
                    sale.saleId(),
                    "PLAYERDATA_PLACEHOLDER_SAVE_FAILURE",
                    exception);
            return;
        }
        clearClientReservationView(session);
        player.closeInventory();
        sessions.remove(session.playerId(), session);
        persistEscrowedMarker(
                player,
                sale.saleId(),
                sale.items(),
                sale.itemManifestSha256(),
                SellSagaState.PREPARED,
                () -> completePreparedEscrow(sale, player));
    }

    private void completePreparedEscrow(SellPreparedSale sale, Player player) {
        transition(
                sale.saleId(),
                SellSagaState.PREPARED,
                SellSagaState.ESCROWED,
                recoveryProof(sale, "ESCROWED"),
                "")
                .whenComplete((result, failure) -> onMain(() -> {
                    Player current = currentPlayer(player);
                    if (failure != null || result == null || !result.accepted()) {
                        saleNavigations.remove(sale.saleId());
                        if (current != null) {
                            playerDataBarriers.remove(current.getUniqueId());
                            message(current, config.retainedMessage(), Map.of());
                        }
                        return;
                    }
                    if (current != null) {
                        playerDataBarriers.remove(current.getUniqueId());
                    }
                    settle(sale.saleId(), sale.playerId());
                }));
    }

    private void settle(UUID saleId, UUID playerId) {
        SellPersistenceService persistence = moneyModule.sellPersistence().orElse(null);
        if (persistence == null) {
            saleNavigations.remove(saleId);
            onMain(() -> {
                Player player = plugin.getServer().getPlayer(playerId);
                if (player != null) {
                    message(player, config.retainedMessage(), Map.of());
                }
            });
            return;
        }
        persistence.settleEscrowed(saleId).whenComplete((result, failure) ->
                onMain(() -> {
                    Player player = plugin.getServer().getPlayer(playerId);
                    if (failure != null || result == null) {
                        saleNavigations.remove(saleId);
                        if (player != null) {
                            message(player, config.retainedMessage(), Map.of());
                        }
                        return;
                    }
                    if (result.accepted()
                            && result.saga().map(saga ->
                            saga.state() == SellSagaState.COMPLETED).orElse(false)) {
                        if (player != null) {
                            NativeSaleLink nativeLink = nativeSessionBySale.get(saleId);
                            UUID nativeSessionId =
                                    nativeLink == null ? null : nativeLink.sessionId();
                            if (nativeSessionId != null
                                    && !stripShulkerRemainderMarkers(
                                    player.getInventory(), nativeSessionId, false)) {
                                message(player, config.retainedMessage(), Map.of());
                                return;
                            }
                            clearRecoveryMarker(player);
                            player.saveData();
                            playerDataBarriers.remove(playerId);
                        }
                        finishNativeSession(
                                saleId, NativeSellSessionState.FINISHED, "");
                        MoneyAmount total = result.saga().orElseThrow().total();
                        plugin.refreshMoneyPresentation(playerId);
                        if (player != null) {
                            message(
                                    player,
                                    config.successMessage(),
                                    Map.of("total", SellValueFormatter.compact(
                                            total,
                                            config.currencySymbol())));
                            sound(player, config.successSound());
                        }
                        if (shouldPublishLiveReceipt(result)) {
                            // Keep the ordinary inventory open until optional cash delivery finishes.
                            // Reopening the origin menu first would make the cash transfer unavailable.
                            publishDurableReceipt(saleId, () -> {
                                if (player != null) finishNavigation(saleId, player);
                                else saleNavigations.remove(saleId);
                            });
                        } else if (player != null) {
                            finishNavigation(saleId, player);
                        } else {
                            saleNavigations.remove(saleId);
                        }
                        return;
                    }
                    if (result.status() == SellStorageStatus.MONEY_REJECTED
                            && result.saga().map(saga ->
                            saga.state() == SellSagaState.RETURN_PENDING).orElse(false)) {
                        if (player != null) {
                            returnEscrow(player, result.saga().orElseThrow());
                        }
                        return;
                    }
                    if (player != null) {
                        message(player, config.retainedMessage(), Map.of());
                    }
                    saleNavigations.remove(saleId);
                }));
    }

    private void returnEscrow(Player player, SellSagaSnapshot saga) {
        SellPersistenceService persistence = moneyModule.sellPersistence().orElse(null);
        if (persistence == null) {
            message(player, config.retainedMessage(), Map.of());
            return;
        }
        persistence.nativeSessionForSale(saga.saleId()).whenComplete((nativeSession, failure) ->
                onMain(() -> {
                    if (failure != null || nativeSession == null) {
                        message(player, config.retainedMessage(), Map.of());
                    } else if (nativeSession.isPresent()) {
                        returnNativeEscrow(player, saga, nativeSession.orElseThrow());
                    } else {
                        returnLegacyEscrow(player, saga);
                    }
                }));
    }

    private void returnLegacyEscrow(Player player, SellSagaSnapshot saga) {
        requirePrimaryThread();
        if (!player.isOnline()) {
            return;
        }
        if (saga.items().stream().anyMatch(item -> !item.hasPlayerSourceSlot())) {
            hold(saga, "NATIVE_SESSION_LINK_MISSING");
            deferForReconnect(player, saga.saleId(), "NATIVE_SESSION_LINK_MISSING", null);
            return;
        }
        playerDataBarriers.add(player.getUniqueId());
        List<Integer> targets = returnTargets(player.getInventory(), saga.items());
        if (targets.size() != saga.items().size()) {
            saleNavigations.remove(saga.saleId());
            playerDataBarriers.remove(player.getUniqueId());
            message(player, config.retainedMessage(), Map.of());
            return;
        }
        List<ItemStack> restored = new ArrayList<>(saga.items().size());
        try {
            for (SellPreparedItem item : saga.items()) {
                if (!MessageDigest.isEqual(
                        item.itemSha256(),
                        SellPayloadCodec.sha256(item.itemBytes()))) {
                    throw new IllegalArgumentException("Stored escrow item hash mismatch.");
                }
                ItemStack stack = ItemStack.deserializeBytes(item.itemBytes());
                if (stack.getType() != item.material()
                        || stack.getAmount() != item.quantity()) {
                    throw new IllegalArgumentException("Stored escrow item identity mismatch.");
                }
                restored.add(stack);
            }
            setRecoveryMarker(player, saga, "RETURNED");
            for (int index = 0; index < targets.size(); index++) {
                player.getInventory().setItem(targets.get(index), restored.get(index));
            }
            player.saveData();
        } catch (RuntimeException exception) {
            saleNavigations.remove(saga.saleId());
            transition(
                    saga.saleId(),
                    SellSagaState.RETURN_PENDING,
                    SellSagaState.MANUAL_HOLD,
                    saga.itemManifestSha256(),
                    "RETURN_BARRIER_FAILURE");
            deferForReconnect(
                    player,
                    saga.saleId(),
                    "PLAYERDATA_RETURN_SAVE_FAILURE",
                    exception);
            return;
        }
        verifyReturnedAndComplete(player, saga);
    }

    private void returnNativeEscrow(
            Player player,
            SellSagaSnapshot saga,
            NativeSellSessionSnapshot nativeSession
    ) {
        requirePrimaryThread();
        if (!player.isOnline()
                || nativeSession.state() != NativeSellSessionState.PREPARED
                || !saga.saleId().equals(nativeSession.saleId())) {
            message(player, config.retainedMessage(), Map.of());
            return;
        }
        playerDataBarriers.add(player.getUniqueId());
        try {
            SellInventorySnapshot post = SellInventorySnapshot.decode(
                    nativeSession.postInventoryBytes());
            if (!sameItemMultiset(
                    post.items(),
                    combinedNativeContents(player.getInventory(), List.of()))) {
                holdNativeSale(saga.saleId(), "NATIVE_RETURN_INVENTORY_CHANGED");
                message(player, config.retainedMessage(), Map.of());
                return;
            }
            if (!returnNativeSaleItems(
                    player.getInventory(), saga, nativeSession.sessionId())) {
                holdNativeSale(saga.saleId(), "NATIVE_RETURN_CAPACITY_CHANGED");
                message(player, config.retainedMessage(), Map.of());
                return;
            }
            setRecoveryMarker(player, saga, "RETURNED");
            player.saveData();
        } catch (RuntimeException exception) {
            holdNativeSale(saga.saleId(), "NATIVE_RETURN_BARRIER_FAILURE");
            deferForReconnect(
                    player, saga.saleId(), "NATIVE_RETURN_BARRIER_FAILURE", exception);
            return;
        }
        verifyReturnedAndComplete(player, saga);
    }

    private void finishNativeSession(
            UUID saleId,
            NativeSellSessionState target,
            String failureCode
    ) {
        SellPersistenceService persistence = moneyModule.sellPersistence().orElse(null);
        if (persistence == null) {
            return;
        }
        NativeSaleLink cached = nativeSessionBySale.remove(saleId);
        if (cached != null) {
            persistence.transitionNativeSession(
                    cached.sessionId(),
                    NativeSellSessionState.PREPARED,
                    target,
                    failureCode);
            return;
        }
        persistence.nativeSessionForSale(saleId).thenAccept(optional -> optional.ifPresent(session -> {
            if (session.state() == NativeSellSessionState.PREPARED) {
                persistence.transitionNativeSession(
                        session.sessionId(),
                        NativeSellSessionState.PREPARED,
                        target,
                        failureCode);
            }
        }));
    }

    private void publishDurableReceipt(UUID saleId) {
        publishDurableReceipt(saleId, () -> {});
    }

    private void publishDurableReceipt(UUID saleId, Runnable afterPayout) {
        SellPersistenceService persistence = moneyModule.sellPersistence().orElse(null);
        if (persistence == null) {
            afterPayout.run();
            return;
        }
        persistence.receipt(saleId).whenComplete((receipt, failure) ->
                onMain(() -> {
                    if (failure != null || receipt == null || receipt.isEmpty()) {
                        plugin.getLogger().severe(
                                "Completed sell " + saleId
                                        + " could not publish its durable live receipt.");
                        afterPayout.run();
                        return;
                    }
                    CompletedSellReceipt durable = receipt.get();
                    plugin.getServer().getPluginManager().callEvent(
                            new CompletedSellEvent(durable));
                    plugin.paySellCash(durable).whenComplete((paid, payoutFailure) ->
                            onMain(afterPayout));
                }));
    }

    static boolean shouldPublishLiveReceipt(SellStorageResult result) {
        return result != null
                && result.status() == SellStorageStatus.APPLIED
                && result.saga()
                .map(saga -> saga.state() == SellSagaState.COMPLETED)
                .orElse(false);
    }

    private void recoverPlayer(Player player, int attempt) {
        requirePrimaryThread();
        if (!accepting || !player.isOnline()) {
            return;
        }
        if (plugin.hasBankInventoryTransfer(player.getUniqueId())) {
            scheduleRecoveryRetry(player, attempt); return;
        }
        if (moneyTerminallyUnavailable()) {
            releaseOrHoldWithoutMoney(player);
            return;
        }
        if (moneyModule.sellPersistence().isEmpty()
                || moneyModule.service().map(service ->
                service.state() == MoneyServiceState.STARTING).orElse(true)) {
            if (attempt == FAST_RECOVERY_ATTEMPTS
                    && recoverySaleId(player).isPresent()) {
                message(player, config.retainedMessage(), Map.of());
            }
            int nextAttempt = Math.min(attempt + 1, 1_000);
            long delay = attempt < FAST_RECOVERY_ATTEMPTS
                    ? 20L
                    : Math.min(
                            200L,
                            20L + (long) (attempt - FAST_RECOVERY_ATTEMPTS) * 10L);
            plugin.getServer().getScheduler().runTaskLater(
                    plugin,
                    () -> recoverPlayer(player, nextAttempt),
                    delay);
            return;
        }
        SellPersistenceService persistence = moneyModule.sellPersistence().orElseThrow();
        persistence.activeNativeSession(player.getUniqueId()).whenComplete((nativeSession, nativeFailure) ->
                onMain(() -> {
                    if (plugin.hasBankInventoryTransfer(player.getUniqueId())) { scheduleRecoveryRetry(player, attempt); return; }
                    if (nativeFailure != null || nativeSession == null) {
                        scheduleRecoveryRetry(player, attempt);
                    } else if (nativeSession.isPresent()) {
                        recoverNativeSession(player, nativeSession.orElseThrow(), attempt);
                    } else {
                        recoverLegacyPlayer(player, attempt, persistence);
                    }
                }));
    }

    private void recoverLegacyPlayer(
            Player player,
            int attempt,
            SellPersistenceService persistence
    ) {
        UUID markerSale = recoverySaleId(player).orElse(null);
        if (markerSale != null) {
            persistence.sale(markerSale).whenComplete((snapshot, failure) ->
                    onMain(() -> {
                        if (failure != null || snapshot == null || snapshot.isEmpty()) {
                            message(player, config.retainedMessage(), Map.of());
                            scheduleRecoveryRetry(player, attempt);
                            return;
                        }
                        recover(player, snapshot.get());
                    }));
            return;
        }
        persistence.activeSale(player.getUniqueId()).whenComplete((active, failure) ->
                onMain(() -> {
                    if (plugin.hasBankInventoryTransfer(player.getUniqueId())) { scheduleRecoveryRetry(player, attempt); return; }
                    if (failure != null || active == null) {
                        scheduleRecoveryRetry(player, attempt);
                        return;
                    }
                    if (active.isPresent()) {
                        recover(player, active.get());
                    } else if (recoverySaleId(player).isEmpty()) {
                        if (!stripShulkerRemainderMarkers(
                                player.getInventory(), null, true)) {
                            message(player, config.retainedMessage(), Map.of());
                            return;
                        }
                        player.saveData();
                        playerDataBarriers.remove(player.getUniqueId());
                    }
                }));
    }

    private void recoverNativeSession(
            Player player,
            NativeSellSessionSnapshot nativeSession,
            int attempt
    ) {
        requirePrimaryThread();
        if (plugin.hasBankInventoryTransfer(player.getUniqueId())) { scheduleRecoveryRetry(player, attempt); return; }
        if (!player.isOnline()
                || !nativeSession.playerId().equals(player.getUniqueId())) {
            return;
        }
        playerDataBarriers.add(player.getUniqueId());
        SellPersistenceService persistence = moneyModule.sellPersistence().orElse(null);
        if (persistence == null) {
            scheduleRecoveryRetry(player, attempt);
            return;
        }
        if (nativeSession.state() == NativeSellSessionState.OPEN) {
            try {
                SellInventorySnapshot baseline = SellInventorySnapshot.decode(
                        nativeSession.baselineBytes());
                List<ItemStack> current = withoutShulkerRemainders(
                        combinedNativeContents(player.getInventory(), List.of()),
                        nativeSession.sessionId());
                // Unlike a live abort, baseline items missing here are
                // expected: they were in the in-memory Sell chest the crash
                // discarded, so the journal must recreate them. That is only
                // sound because leavesTrackedSellArea() refuses every route
                // (offhand swap, bundle insert/extract, drop, clone) by which
                // a journaled item could leave the 36 slots + chest while the
                // session is open. A new escape route is a duplication here.
                if (!restoreBaselineWithExtras(
                        player.getInventory(), baseline, current, false)) {
                    List<ItemStack> surplus = unmatchedNativeExtras(
                            current, baseline.items());
                    baseline.restore(player.getInventory());
                    returnOrDropNativeItems(player, surplus);
                }
                clearRecoveryMarker(player);
                player.saveData();
                persistence.transitionNativeSession(
                        nativeSession.sessionId(),
                        NativeSellSessionState.OPEN,
                        NativeSellSessionState.RESTORED,
                        "CRASH_RECOVERY").whenComplete((result, failure) -> onMain(() -> {
                            if (failure == null && result != null && result.accepted()) {
                                playerDataBarriers.remove(player.getUniqueId());
                            } else {
                                scheduleRecoveryRetry(player, attempt);
                            }
                        }));
            } catch (RuntimeException exception) {
                persistence.transitionNativeSession(
                        nativeSession.sessionId(),
                        NativeSellSessionState.OPEN,
                        NativeSellSessionState.MANUAL_HOLD,
                        "OPEN_RECOVERY_DECODE_FAILED");
                message(player, config.retainedMessage(), Map.of());
            }
            return;
        }
        if (nativeSession.state() != NativeSellSessionState.PREPARED
                || nativeSession.saleId() == null) {
            playerDataBarriers.remove(player.getUniqueId());
            return;
        }
        persistence.sale(nativeSession.saleId()).whenComplete((sale, failure) -> onMain(() -> {
            if (failure != null || sale == null || sale.isEmpty()) {
                scheduleRecoveryRetry(player, attempt);
                return;
            }
            recoverNativePrepared(player, nativeSession, sale.orElseThrow());
        }));
    }

    private void recoverNativePrepared(
            Player player,
            NativeSellSessionSnapshot nativeSession,
            SellSagaSnapshot saga
    ) {
        requirePrimaryThread();
        if (plugin.hasBankInventoryTransfer(player.getUniqueId())) { scheduleRecoveryRetry(player, 0); return; }
        SellInventorySnapshot baseline;
        SellInventorySnapshot post;
        try {
            baseline = SellInventorySnapshot.decode(nativeSession.baselineBytes());
            post = SellInventorySnapshot.decode(nativeSession.postInventoryBytes());
        } catch (RuntimeException exception) {
            holdNativeSale(saga.saleId(), "NATIVE_RECOVERY_DECODE_FAILED");
            message(player, config.retainedMessage(), Map.of());
            return;
        }
        List<ItemStack> current = combinedNativeContents(player.getInventory(), List.of());
        boolean hasPost = sameItemMultiset(post.items(), current);
        boolean hasBaseline = sameItemMultiset(baseline.items(), current);
        nativeSessionBySale.put(
                saga.saleId(),
                new NativeSaleLink(nativeSession.sessionId(), player.getUniqueId()));

        if (saga.state() == SellSagaState.PREPARED) {
            if (hasBaseline && hasPost) {
                // Baseline and post-close inventory are the same multiset when
                // the sold stacks were picked up during the session (or were
                // replaced by identical pickups). The inventory then cannot say
                // whether the escrow left it, so only the verified playerdata
                // phase can: ESCROWED means the post state was saved. Anything
                // else is ambiguous, and cancelling would leave the escrowed
                // items neither returned nor paid.
                if (recoveryPhase(player, saga).filter("ESCROWED"::equals).isPresent()) {
                    persistNativeEscrowedMarker(player, saga);
                } else {
                    holdNativeSale(saga.saleId(), "NATIVE_BASELINE_POST_INDISTINGUISHABLE");
                    message(player, config.retainedMessage(), Map.of());
                }
            } else if (hasBaseline) {
                transition(
                        saga.saleId(),
                        SellSagaState.PREPARED,
                        SellSagaState.CANCELLED,
                        saga.itemManifestSha256(),
                        "NATIVE_ITEMS_RETAINED").whenComplete((result, failure) ->
                        finishNativeSession(
                                saga.saleId(), NativeSellSessionState.RESTORED,
                                "NATIVE_ITEMS_RETAINED"));
                clearRecoveryMarker(player);
                player.saveData();
                playerDataBarriers.remove(player.getUniqueId());
            } else if (hasPost) {
                persistNativeEscrowedMarker(player, saga);
            } else {
                holdNativeSale(saga.saleId(), "NATIVE_PREPARED_INVENTORY_DIVERGED");
                message(player, config.retainedMessage(), Map.of());
            }
            return;
        }
        if (saga.state() == SellSagaState.ESCROWED && hasPost) {
            settle(saga.saleId(), saga.playerId());
        } else if (saga.state() == SellSagaState.RETURN_PENDING && hasPost) {
            returnNativeEscrow(player, saga, nativeSession);
        } else if (saga.state() == SellSagaState.COMPLETED) {
            if (!stripShulkerRemainderMarkers(
                    player.getInventory(), nativeSession.sessionId(), false)) {
                message(player, config.retainedMessage(), Map.of());
                return;
            }
            clearRecoveryMarker(player);
            player.saveData();
            playerDataBarriers.remove(player.getUniqueId());
            finishNativeSession(saga.saleId(), NativeSellSessionState.FINISHED, "");
        } else if ((saga.state() == SellSagaState.CANCELLED
                || saga.state() == SellSagaState.RETURNED) && (hasPost || hasBaseline)) {
            if (hasPost) {
                if (!returnNativeSaleItems(
                        player.getInventory(), saga, nativeSession.sessionId())) {
                    holdNativeSale(saga.saleId(), "NATIVE_RECOVERY_RETURN_CAPACITY_CHANGED");
                    message(player, config.retainedMessage(), Map.of());
                    return;
                }
            }
            clearRecoveryMarker(player);
            player.saveData();
            playerDataBarriers.remove(player.getUniqueId());
            finishNativeSession(
                    saga.saleId(), NativeSellSessionState.RESTORED, "RECOVERED_RETURN");
        } else {
            holdNativeSale(saga.saleId(), "NATIVE_RECOVERY_INVENTORY_DIVERGED");
            message(player, config.retainedMessage(), Map.of());
        }
    }

    private void persistNativeEscrowedMarker(Player player, SellSagaSnapshot saga) {
        requirePrimaryThread();
        try {
            setRecoveryMarker(player, saga, "ESCROWED");
            player.saveData();
        } catch (RuntimeException exception) {
            holdNativeSale(saga.saleId(), "NATIVE_PLAYERDATA_SAVE_FAILURE");
            deferForReconnect(
                    player, saga.saleId(), "NATIVE_PLAYERDATA_SAVE_FAILURE", exception);
            return;
        }
        verifyPlayerData(player, saga.saleId(), saga.itemManifestSha256(), "ESCROWED", verified -> {
            if (!verified.verified()) {
                deferForReconnect(player, saga.saleId(), verified.failureCode(), null);
                return;
            }
            transition(
                    saga.saleId(),
                    SellSagaState.PREPARED,
                    SellSagaState.ESCROWED,
                    recoveryProof(saga, "ESCROWED"),
                    "").whenComplete((result, failure) -> onMain(() -> {
                        if (failure != null || result == null || !result.accepted()) {
                            deferForReconnect(
                                    player, saga.saleId(),
                                    "NATIVE_ESCROW_TRANSITION_UNCERTAIN", failure);
                            return;
                        }
                        settle(saga.saleId(), saga.playerId());
                    }));
        });
    }

    static boolean isItemMultisetSubset(List<ItemStack> subset, List<ItemStack> superset) {
        List<ItemStack> remaining = new ArrayList<>();
        for (ItemStack stack : superset) {
            if (!emptyStatic(stack)) {
                remaining.add(stack.clone());
            }
        }
        for (ItemStack wanted : subset) {
            int amount = wanted.getAmount();
            for (int index = 0; index < remaining.size() && amount > 0; index++) {
                ItemStack candidate = remaining.get(index);
                if (!wanted.isSimilar(candidate)) {
                    continue;
                }
                int used = Math.min(amount, candidate.getAmount());
                amount -= used;
                candidate.setAmount(candidate.getAmount() - used);
                if (candidate.getAmount() == 0) {
                    remaining.remove(index--);
                }
            }
            if (amount != 0) {
                return false;
            }
        }
        return true;
    }

    private boolean returnNativeSaleItems(
            PlayerInventory inventory,
            SellSagaSnapshot saga,
            UUID nativeSessionId
    ) {
        try {
            ItemStack[] slots = new ItemStack[SellInventorySnapshot.SLOT_COUNT];
            Map<UUID, Integer> remainderSlots = new HashMap<>();
            for (int slot = 0; slot < slots.length; slot++) {
                ItemStack current = inventory.getItem(slot);
                slots[slot] = empty(current) ? null : current.clone();
                if (slots[slot] == null) {
                    continue;
                }
                Optional<SellShulkerTransfer.Marker> marker =
                        shulkerTransfer.remainderMarker(slots[slot]);
                if (marker.isPresent()
                        && marker.orElseThrow().sessionId().equals(nativeSessionId)
                        && remainderSlots.putIfAbsent(
                        marker.orElseThrow().groupId(), slot) != null) {
                    return false;
                }
            }

            Set<UUID> restoredGroups = new HashSet<>();
            List<ItemStack> directReturns = new ArrayList<>();
            for (SellPreparedItem prepared : saga.items()) {
                if (!MessageDigest.isEqual(
                        prepared.itemSha256(),
                        SellPayloadCodec.sha256(prepared.itemBytes()))) {
                    return false;
                }
                ItemStack item = ItemStack.deserializeBytes(prepared.itemBytes());
                if (empty(item)
                        || item.getType() != prepared.material()
                        || item.getAmount() != prepared.quantity()) {
                    return false;
                }
                Optional<SellShulkerTransfer.Marker> marker =
                        shulkerTransfer.contentMarker(item);
                if (marker.isEmpty()) {
                    directReturns.add(item);
                    continue;
                }
                SellShulkerTransfer.Marker content = marker.orElseThrow();
                if (!content.sessionId().equals(nativeSessionId)) {
                    return false;
                }
                Integer remainderSlot = remainderSlots.get(content.groupId());
                if (remainderSlot == null) {
                    return false;
                }
                ItemStack restoredContent = shulkerTransfer.stripContentMarker(item);
                slots[remainderSlot] = shulkerTransfer.restoreContent(
                        slots[remainderSlot], content.slot(), restoredContent);
                restoredGroups.add(content.groupId());
            }

            if (!restoredGroups.equals(remainderSlots.keySet())) {
                return false;
            }
            for (UUID group : restoredGroups) {
                int slot = remainderSlots.get(group);
                slots[slot] = shulkerTransfer.stripRemainderMarker(slots[slot]);
            }
            for (ItemStack item : directReturns) {
                if (!addToNativeStorage(slots, item)) {
                    return false;
                }
            }
            for (int slot = 0; slot < slots.length; slot++) {
                inventory.setItem(slot, slots[slot]);
            }
            return true;
        } catch (RuntimeException | LinkageError exception) {
            return false;
        }
    }

    /**
     * True once Money can no longer serve Sell recovery in this process.
     *
     * <p>FAILED, CLOSING and CLOSED never return to READY without a restart,
     * so waiting on them held every joining player behind the barrier forever
     * (no commands, no inventory, no damage). STARTING, NEW and the
     * recoverable ROUTING_CONFLICT keep the old wait.
     */
    boolean moneyTerminallyUnavailable() {
        MoneyServiceState state = moneyModule.service()
                .map(service -> service.state())
                .orElse(null);
        if (state == null) {
            CompletableFuture<com.shotzok.economy.money.MoneyStartupResult> startup =
                    moneyModule.startupResult();
            if (startup == null || !startup.isDone() || startup.isCompletedExceptionally()) {
                return false;
            }
            com.shotzok.economy.money.MoneyStartupResult result = startup.getNow(null);
            state = result == null ? null : result.state();
        }
        return state == MoneyServiceState.FAILED
                || state == MoneyServiceState.CLOSING
                || state == MoneyServiceState.CLOSED;
    }

    /**
     * Recovery decision when Money is terminally unavailable.
     *
     * <p>A player with no Sell evidence in playerdata or their slots has
     * nothing SQLite could reconcile, so the barrier is released. Every open
     * menu and pending sale leaves a verified playerdata marker (NATIVE_OPEN,
     * PLACEHOLDERS, ESCROWED or RETURNED) and escrow placeholders or shulker
     * remainders carry item markers; such a player stays held, because
     * releasing them would let the inventory drift away from the journal that
     * the next healthy start will reconcile against.
     */
    private void releaseOrHoldWithoutMoney(Player player) {
        if (!hasSellRecoveryEvidence(player)) {
            playerDataBarriers.remove(player.getUniqueId());
            return;
        }
        plugin.getLogger().severe(
                "Sell recovery for " + player.getName() + " (" + player.getUniqueId()
                        + ") is held: playerdata carries a Sell recovery marker but Money is"
                        + " unavailable. Repair Money and restart; do not edit the"
                        + " player's inventory or the sale by hand.");
        message(player, config.retainedMessage(), Map.of());
    }

    boolean hasSellRecoveryEvidence(Player player) {
        try {
            PersistentDataContainer data = player.getPersistentDataContainer();
            if (data.has(recoverySaleKey) || data.has(recoveryPhaseKey)
                    || data.has(recoveryManifestKey)) {
                return true;
            }
            PlayerInventory inventory = player.getInventory();
            for (int slot = 0; slot < SellInventorySnapshot.SLOT_COUNT; slot++) {
                ItemStack item = inventory.getItem(slot);
                if (empty(item)) {
                    continue;
                }
                if (item.getPersistentDataContainer().has(placeholderSaleKey)
                        || shulkerTransfer.remainderMarker(item).isPresent()) {
                    return true;
                }
            }
            return false;
        } catch (RuntimeException exception) {
            // Unreadable evidence is not proof of absence.
            return true;
        }
    }

    private void scheduleRecoveryRetry(Player player, int attempt) {
        requirePrimaryThread();
        if (!accepting || !player.isOnline()) {
            return;
        }
        int nextAttempt = Math.min(attempt + 1, 1_000);
        long delay = Math.min(200L, 20L + (long) attempt * 10L);
        plugin.getServer().getScheduler().runTaskLater(
                plugin,
                () -> recoverPlayer(player, nextAttempt),
                delay);
    }

    private void recover(Player player, SellSagaSnapshot saga) {
        requirePrimaryThread();
        if (plugin.hasBankInventoryTransfer(player.getUniqueId())) { scheduleRecoveryRetry(player, 0); return; }
        if (!player.isOnline() || !saga.playerId().equals(player.getUniqueId())) {
            return;
        }
        if (saga.items().stream().anyMatch(item -> !item.hasPlayerSourceSlot())) {
            // A completed native journal is no longer in activeNativeSession,
            // but an older playerdata marker can still refer to its sale.
            SellPersistenceService persistence = moneyModule.sellPersistence().orElse(null);
            if (persistence == null) {
                message(player, config.retainedMessage(), Map.of());
                return;
            }
            persistence.nativeSessionForSale(saga.saleId()).whenComplete((nativeSession, failure) ->
                    onMain(() -> {
                        if (currentPlayer(player) != player) {
                            return;
                        }
                        if (failure != null || nativeSession == null) {
                            message(player, config.retainedMessage(), Map.of());
                        } else if (nativeSession.isPresent()
                                && nativeSession.orElseThrow().playerId().equals(player.getUniqueId())
                                && saga.saleId().equals(nativeSession.orElseThrow().saleId())) {
                            recoverNativePrepared(player, nativeSession.orElseThrow(), saga);
                        } else {
                            hold(saga, "NATIVE_SESSION_LINK_MISSING");
                            deferForReconnect(player, saga.saleId(), "NATIVE_SESSION_LINK_MISSING", null);
                        }
                    }));
            return;
        }
        if (saga.state().terminal()) {
            if (saga.state() == SellSagaState.CANCELLED
                    && !allOriginals(player, saga)) {
                saleNavigations.remove(saga.saleId());
                playerDataBarriers.add(player.getUniqueId());
                deferForReconnect(
                        player,
                        saga.saleId(),
                        "AMBIGUOUS_CANCELLED_RECOVERY",
                        null);
            } else if (saga.state() != SellSagaState.MANUAL_HOLD) {
                clearRecoveryMarker(player);
                player.saveData();
                playerDataBarriers.remove(player.getUniqueId());
                finishNavigation(saga.saleId(), player);
            } else {
                saleNavigations.remove(saga.saleId());
                message(player, config.retainedMessage(), Map.of());
            }
            return;
        }
        String phase = recoveryPhase(player, saga).orElse("");
        switch (saga.state()) {
            case PREPARED -> recoverPrepared(player, saga, phase);
            case ESCROWED -> recoverEscrowed(player, saga, phase);
            case RETURN_PENDING -> recoverReturnPending(player, saga, phase);
            default -> {
                saleNavigations.remove(saga.saleId());
                message(player, config.retainedMessage(), Map.of());
            }
        }
    }

    private void recoverPrepared(Player player, SellSagaSnapshot saga, String phase) {
        if (phase.equals("ESCROWED")) {
            playerDataBarriers.add(player.getUniqueId());
            verifyPlayerData(
                    player,
                    saga.saleId(),
                    saga.itemManifestSha256(),
                    "ESCROWED",
                    result -> {
                        if (!result.verified()) {
                            deferForReconnect(
                                    player,
                                    saga.saleId(),
                                    result.failureCode(),
                                    null);
                            return;
                        }
                        completeRecoveredPreparedEscrow(player, saga);
                    });
            return;
        }
        if (phase.equals("PLACEHOLDERS")) {
            playerDataBarriers.add(player.getUniqueId());
            if (!allPlaceholders(player, saga)) {
                hold(saga, "AMBIGUOUS_PREPARED_RECOVERY");
                deferForReconnect(
                        player,
                        saga.saleId(),
                        "AMBIGUOUS_PREPARED_RECOVERY",
                        null);
                return;
            }
            persistEscrowedMarker(
                    player,
                    saga.saleId(),
                    saga.items(),
                    saga.itemManifestSha256(),
                    SellSagaState.PREPARED,
                    () -> completeRecoveredPreparedEscrow(player, saga));
            return;
        }
        if (phase.isEmpty() && allOriginals(player, saga)) {
            transition(
                    saga.saleId(),
                    SellSagaState.PREPARED,
                    SellSagaState.CANCELLED,
                    saga.itemManifestSha256(),
                    "RECOVERY_ORIGINALS_PRESENT")
                    .whenComplete((result, failure) -> onMain(() -> {
                        Player current = currentPlayer(player);
                        if (failure != null || result == null || !result.accepted()) {
                            saleNavigations.remove(saga.saleId());
                            return;
                        }
                        if (current != null) {
                            finishNavigation(saga.saleId(), current);
                        } else {
                            saleNavigations.remove(saga.saleId());
                        }
                    }));
            playerDataBarriers.remove(player.getUniqueId());
            return;
        }
        hold(saga, "AMBIGUOUS_PREPARED_RECOVERY");
        deferForReconnect(
                player,
                saga.saleId(),
                "AMBIGUOUS_PREPARED_RECOVERY",
                null);
    }

    private void recoverEscrowed(Player player, SellSagaSnapshot saga, String phase) {
        playerDataBarriers.add(player.getUniqueId());
        if (phase.equals("PLACEHOLDERS")) {
            if (!allPlaceholders(player, saga)) {
                hold(saga, "AMBIGUOUS_ESCROWED_RECOVERY");
                deferForReconnect(
                        player,
                        saga.saleId(),
                        "AMBIGUOUS_ESCROWED_RECOVERY",
                        null);
                return;
            }
            persistEscrowedMarker(
                    player,
                    saga.saleId(),
                    saga.items(),
                    saga.itemManifestSha256(),
                    SellSagaState.ESCROWED,
                    () -> {
                        playerDataBarriers.remove(player.getUniqueId());
                        settle(saga.saleId(), saga.playerId());
                    });
            return;
        }
        if (phase.equals("ESCROWED")) {
            verifyPlayerData(
                    player,
                    saga.saleId(),
                    saga.itemManifestSha256(),
                    "ESCROWED",
                    result -> {
                        if (!result.verified()) {
                            deferForReconnect(
                                    player,
                                    saga.saleId(),
                                    result.failureCode(),
                                    null);
                            return;
                        }
                        playerDataBarriers.remove(player.getUniqueId());
                        settle(saga.saleId(), saga.playerId());
                    });
            return;
        }
        hold(saga, "AMBIGUOUS_ESCROWED_RECOVERY");
        deferForReconnect(
                player,
                saga.saleId(),
                "AMBIGUOUS_ESCROWED_RECOVERY",
                null);
    }

    private void recoverReturnPending(Player player, SellSagaSnapshot saga, String phase) {
        playerDataBarriers.add(player.getUniqueId());
        if (phase.equals("RETURNED")) {
            verifyReturnedAndComplete(player, saga);
            return;
        }
        if (phase.equals("PLACEHOLDERS")) {
            if (!allPlaceholders(player, saga)) {
                hold(saga, "AMBIGUOUS_RETURN_RECOVERY");
                deferForReconnect(
                        player,
                        saga.saleId(),
                        "AMBIGUOUS_RETURN_RECOVERY",
                        null);
                return;
            }
            persistEscrowedMarker(
                    player,
                    saga.saleId(),
                    saga.items(),
                    saga.itemManifestSha256(),
                    SellSagaState.RETURN_PENDING,
                    () -> returnEscrow(player, saga));
            return;
        }
        if (phase.equals("ESCROWED")) {
            verifyPlayerData(
                    player,
                    saga.saleId(),
                    saga.itemManifestSha256(),
                    "ESCROWED",
                    result -> {
                        if (!result.verified()) {
                            deferForReconnect(
                                    player,
                                    saga.saleId(),
                                    result.failureCode(),
                                    null);
                            return;
                        }
                        returnEscrow(player, saga);
                    });
            return;
        }
        hold(saga, "AMBIGUOUS_RETURN_RECOVERY");
        deferForReconnect(
                player,
                saga.saleId(),
                "AMBIGUOUS_RETURN_RECOVERY",
                null);
    }

    private void completeRecoveredPreparedEscrow(
            Player player,
            SellSagaSnapshot saga
    ) {
        transition(
                saga.saleId(),
                SellSagaState.PREPARED,
                SellSagaState.ESCROWED,
                recoveryProof(saga, "ESCROWED"),
                "")
                .whenComplete((result, failure) -> onMain(() -> {
                    Player current = currentPlayer(player);
                    if (failure != null || result == null || !result.accepted()) {
                        saleNavigations.remove(saga.saleId());
                        if (current != null) {
                            playerDataBarriers.remove(current.getUniqueId());
                            message(current, config.retainedMessage(), Map.of());
                        }
                        return;
                    }
                    if (current != null) {
                        playerDataBarriers.remove(current.getUniqueId());
                    }
                    settle(saga.saleId(), saga.playerId());
                }));
    }

    private void persistEscrowedMarker(
            Player player,
            UUID saleId,
            List<SellPreparedItem> items,
            byte[] manifest,
            SellSagaState expectedState,
            Runnable afterVerified
    ) {
        requirePrimaryThread();
        playerDataBarriers.add(player.getUniqueId());
        if (!recoveryPhase(player, saleId, manifest).orElse("")
                .equals("PLACEHOLDERS")
                || !allPlaceholders(player, saleId, items, manifest)) {
            transition(
                    saleId,
                    expectedState,
                    SellSagaState.MANUAL_HOLD,
                    manifest,
                    "AMBIGUOUS_PLACEHOLDER_BARRIER");
            deferForReconnect(
                    player,
                    saleId,
                    "AMBIGUOUS_PLACEHOLDER_BARRIER",
                    null);
            return;
        }
        verifyPlayerData(
                player,
                saleId,
                manifest,
                "PLACEHOLDERS",
                placeholders -> {
                    if (!placeholders.verified()) {
                        deferForReconnect(
                                player,
                                saleId,
                                placeholders.failureCode(),
                                null);
                        return;
                    }
                    if (!recoveryPhase(player, saleId, manifest).orElse("")
                            .equals("PLACEHOLDERS")
                            || !allPlaceholders(player, saleId, items, manifest)) {
                        transition(
                                saleId,
                                expectedState,
                                SellSagaState.MANUAL_HOLD,
                                manifest,
                                "PLACEHOLDERS_CHANGED_AFTER_DURABLE_SAVE");
                        deferForReconnect(
                                player,
                                saleId,
                                "PLACEHOLDERS_CHANGED_AFTER_DURABLE_SAVE",
                                null);
                        return;
                    }
                    try {
                        for (SellPreparedItem item : items) {
                            player.getInventory().setItem(item.sourceSlot(), null);
                        }
                        setRecoveryMarker(player, saleId, manifest, "ESCROWED");
                        player.saveData();
                    } catch (RuntimeException exception) {
                        transition(
                                saleId,
                                expectedState,
                                SellSagaState.MANUAL_HOLD,
                                manifest,
                                "ESCROW_PLAYERDATA_SAVE_FAILURE");
                        deferForReconnect(
                                player,
                                saleId,
                                "ESCROW_PLAYERDATA_SAVE_FAILURE",
                                exception);
                        return;
                    }
                    verifyPlayerData(
                            player,
                            saleId,
                            manifest,
                            "ESCROWED",
                            escrowed -> {
                                if (!escrowed.verified()) {
                                    deferForReconnect(
                                            player,
                                            saleId,
                                            escrowed.failureCode(),
                                            null);
                                    return;
                                }
                                afterVerified.run();
                            });
                });
    }

    private void verifyReturnedAndComplete(
            Player player,
            SellSagaSnapshot saga
    ) {
        requirePrimaryThread();
        playerDataBarriers.add(player.getUniqueId());
        verifyPlayerData(
                player,
                saga.saleId(),
                saga.itemManifestSha256(),
                "RETURNED",
                verified -> {
                    if (!verified.verified()) {
                        deferForReconnect(
                                player,
                                saga.saleId(),
                                verified.failureCode(),
                                null);
                        return;
                    }
                    transition(
                            saga.saleId(),
                            SellSagaState.RETURN_PENDING,
                            SellSagaState.RETURNED,
                            recoveryProof(saga, "RETURNED"),
                            "")
                            .whenComplete((result, failure) -> onMain(() -> {
                                Player current = currentPlayer(player);
                                if (failure != null
                                        || result == null
                                        || !result.accepted()) {
                                    saleNavigations.remove(saga.saleId());
                                    if (current != null) {
                                        deferForReconnect(
                                                current,
                                                saga.saleId(),
                                                "RETURN_TRANSITION_UNCERTAIN",
                                                failure);
                                    }
                                    return;
                                }
                                finishNativeSession(
                                        saga.saleId(), NativeSellSessionState.RESTORED, "");
                                if (current != null) {
                                    clearRecoveryMarker(current);
                                    current.saveData();
                                    playerDataBarriers.remove(current.getUniqueId());
                                    message(
                                            current,
                                            config.retainedMessage(),
                                            Map.of());
                                    finishNavigation(saga.saleId(), current);
                                }
                            }));
                });
    }

    private void verifyPlayerData(
            Player player,
            UUID saleId,
            byte[] manifest,
            String phase,
            Consumer<PlayerDataDurabilityVerifier.Result> continuation
    ) {
        verifyPlayerData(
                player,
                saleId,
                manifest,
                phase,
                continuation,
                0);
    }

    private void verifyPlayerData(
            Player player,
            UUID saleId,
            byte[] manifest,
            String phase,
            Consumer<PlayerDataDurabilityVerifier.Result> continuation,
            int contentionAttempt
    ) {
        requirePrimaryThread();
        UUID playerId = player.getUniqueId();
        if (!playerDataVerificationInFlight.add(playerId)) {
            if (contentionAttempt >= 100) {
                continuation.accept(
                        new PlayerDataDurabilityVerifier.Result(
                                PlayerDataDurabilityVerifier.Status.UNAVAILABLE,
                                "PLAYERDATA_VERIFICATION_CONTENTION"));
                return;
            }
            plugin.getServer().getScheduler().runTaskLater(
                    plugin,
                    () -> {
                        Player current = currentPlayer(player);
                        if (current == null) {
                            return;
                        }
                        if (!recoveryPhase(current, saleId, manifest)
                                .filter(phase::equals)
                                .isPresent()) {
                            recoverPlayer(current, 0);
                            return;
                        }
                        verifyPlayerData(
                                current,
                                saleId,
                                manifest,
                                phase,
                                continuation,
                                contentionAttempt + 1);
                    },
                    2L);
            return;
        }
        PlayerDataDurabilityVerifier verifier = playerDataVerifier;
        if (verifier == null) {
            playerDataVerificationInFlight.remove(playerId);
            continuation.accept(new PlayerDataDurabilityVerifier.Result(
                    PlayerDataDurabilityVerifier.Status.UNAVAILABLE,
                    "PLAYERDATA_VERIFIER_UNAVAILABLE"));
            return;
        }
        PlayerDataDurabilityVerifier.Marker marker =
                new PlayerDataDurabilityVerifier.Marker(saleId, phase, manifest);
        verifier.verify(playerId, marker).whenComplete((result, failure) ->
                onMain(() -> {
                    playerDataVerificationInFlight.remove(playerId);
                    Player current = currentPlayer(player);
                    if (current == null) {
                        return;
                    }
                    if (failure != null || result == null) {
                        continuation.accept(
                                new PlayerDataDurabilityVerifier.Result(
                                        PlayerDataDurabilityVerifier.Status.UNAVAILABLE,
                                        "PLAYERDATA_VERIFICATION_FAILURE"));
                        return;
                    }
                    continuation.accept(result);
                }));
    }

    private Player currentPlayer(Player expected) {
        Player current = plugin.getServer().getPlayer(expected.getUniqueId());
        return current == expected && current.isOnline() ? current : null;
    }

    private void deferForReconnect(
            Player player,
            UUID saleId,
            String failureCode,
            Throwable failure
    ) {
        requirePrimaryThread();
        String text = "Sell sale " + saleId
                + " is awaiting a verified playerdata recovery after "
                + safe(failureCode) + "; no Money settlement was inferred.";
        if (failure == null) {
            plugin.getLogger().severe(text);
        } else {
            plugin.getLogger().log(Level.SEVERE, text, failure);
        }
        message(player, config.retainedMessage(), Map.of());
        if (player.isOnline()) {
            player.kick(ConfigText.parse(config.retainedMessage().text()));
        }
    }

    private void hold(SellSagaSnapshot saga, String code) {
        transition(
                saga.saleId(),
                saga.state(),
                SellSagaState.MANUAL_HOLD,
                saga.itemManifestSha256(),
                code);
    }

    private java.util.concurrent.CompletableFuture<SellStorageResult> transition(
            UUID saleId,
            SellSagaState expected,
            SellSagaState target,
            byte[] proof,
            String failureCode
    ) {
        SellPersistenceService persistence = moneyModule.sellPersistence().orElse(null);
        if (persistence == null) {
            return java.util.concurrent.CompletableFuture.completedFuture(
                    new SellStorageResult(
                            saleId,
                            SellStorageStatus.STORAGE_UNAVAILABLE,
                            Optional.empty(),
                            "SELL_PERSISTENCE_UNAVAILABLE"));
        }
        return persistence.transition(
                saleId,
                expected,
                target,
                proof,
                failureCode);
    }

    private void cancelPrepared(UUID saleId) {
        transition(
                saleId,
                SellSagaState.PREPARED,
                SellSagaState.CANCELLED,
                null,
                "SESSION_ENDED_BEFORE_ESCROW");
    }

    private ItemStack placeholder(SellPreparedSale sale, int ordinal) {
        ItemStack stack = new ItemStack(Material.BARRIER);
        stack.editMeta(meta -> {
            meta.displayName(ConfigText.parse("<red>Securing sale...</red>"));
            PersistentDataContainer data = meta.getPersistentDataContainer();
            data.set(placeholderSaleKey, PersistentDataType.STRING, sale.saleId().toString());
            data.set(placeholderOrdinalKey, PersistentDataType.INTEGER, ordinal);
            data.set(
                    placeholderManifestKey,
                    PersistentDataType.BYTE_ARRAY,
                    sale.itemManifestSha256());
            data.set(controlKey, PersistentDataType.BYTE, (byte) 1);
        });
        return stack;
    }

    private boolean isPlaceholder(
            ItemStack stack,
            UUID saleId,
            int ordinal,
            byte[] manifest
    ) {
        if (stack == null || stack.getType() != Material.BARRIER) {
            return false;
        }
        PersistentDataContainerView data = stack.getPersistentDataContainer();
        String storedSale = data.get(placeholderSaleKey, PersistentDataType.STRING);
        Integer storedOrdinal = data.get(placeholderOrdinalKey, PersistentDataType.INTEGER);
        byte[] storedManifest = data.get(
                placeholderManifestKey,
                PersistentDataType.BYTE_ARRAY);
        return saleId.toString().equals(storedSale)
                && storedOrdinal != null
                && storedOrdinal == ordinal
                && storedManifest != null
                && MessageDigest.isEqual(storedManifest, manifest);
    }

    private boolean allPlaceholders(Player player, SellSagaSnapshot saga) {
        return allPlaceholders(
                player,
                saga.saleId(),
                saga.items(),
                saga.itemManifestSha256());
    }

    private boolean allPlaceholders(
            Player player,
            UUID saleId,
            List<SellPreparedItem> items,
            byte[] manifest
    ) {
        for (SellPreparedItem item : items) {
            if (!isPlaceholder(
                    player.getInventory().getItem(item.sourceSlot()),
                    saleId,
                    item.ordinal(),
                    manifest)) {
                return false;
            }
        }
        return true;
    }

    private boolean allOriginals(Player player, SellSagaSnapshot saga) {
        for (SellPreparedItem item : saga.items()) {
            if (!exactItem(
                    player.getInventory().getItem(item.sourceSlot()),
                    item.itemBytes())) {
                return false;
            }
        }
        return true;
    }

    private void setRecoveryMarker(Player player, SellPreparedSale sale, String phase) {
        setRecoveryMarker(
                player,
                sale.saleId(),
                sale.itemManifestSha256(),
                phase);
    }

    private void setRecoveryMarker(Player player, SellSagaSnapshot saga, String phase) {
        setRecoveryMarker(
                player,
                saga.saleId(),
                saga.itemManifestSha256(),
                phase);
    }

    private void setRecoveryMarker(
            Player player,
            UUID saleId,
            byte[] manifest,
            String phase
    ) {
        PersistentDataContainer data = player.getPersistentDataContainer();
        data.set(recoverySaleKey, PersistentDataType.STRING, saleId.toString());
        data.set(recoveryPhaseKey, PersistentDataType.STRING, phase);
        data.set(recoveryManifestKey, PersistentDataType.BYTE_ARRAY, manifest.clone());
    }

    private void clearRecoveryMarker(Player player) {
        PersistentDataContainer data = player.getPersistentDataContainer();
        data.remove(recoverySaleKey);
        data.remove(recoveryPhaseKey);
        data.remove(recoveryManifestKey);
    }

    private Optional<UUID> recoverySaleId(Player player) {
        String raw = player.getPersistentDataContainer().get(
                recoverySaleKey,
                PersistentDataType.STRING);
        if (raw == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(UUID.fromString(raw));
        } catch (IllegalArgumentException exception) {
            return Optional.empty();
        }
    }

    private Optional<String> recoveryPhase(Player player, SellSagaSnapshot saga) {
        return recoveryPhase(
                player,
                saga.saleId(),
                saga.itemManifestSha256());
    }

    private Optional<String> recoveryPhase(
            Player player,
            UUID saleId,
            byte[] expectedManifest
    ) {
        PersistentDataContainer data = player.getPersistentDataContainer();
        String rawSale = data.get(recoverySaleKey, PersistentDataType.STRING);
        String phase = data.get(recoveryPhaseKey, PersistentDataType.STRING);
        byte[] manifest = data.get(recoveryManifestKey, PersistentDataType.BYTE_ARRAY);
        if (!saleId.toString().equals(rawSale)
                || phase == null
                || manifest == null
                || !MessageDigest.isEqual(manifest, expectedManifest)) {
            return Optional.empty();
        }
        return Optional.of(phase);
    }

    private byte[] recoveryProof(SellPreparedSale sale, String phase) {
        return SellPayloadCodec.recoveryProof(
                sale.saleId(),
                sale.itemManifestSha256(),
                phase);
    }

    private byte[] recoveryProof(SellSagaSnapshot saga, String phase) {
        return SellPayloadCodec.recoveryProof(
                saga.saleId(),
                saga.itemManifestSha256(),
                phase);
    }

    private List<Integer> returnTargets(
            PlayerInventory inventory,
            List<SellPreparedItem> items
    ) {
        Set<Integer> chosen = new HashSet<>();
        List<Integer> result = new ArrayList<>();
        for (SellPreparedItem item : items) {
            int preferred = item.sourceSlot();
            if (empty(inventory.getItem(preferred)) && chosen.add(preferred)) {
                result.add(preferred);
                continue;
            }
            int free = -1;
            for (int slot = 0; slot < 36; slot++) {
                if (!chosen.contains(slot) && empty(inventory.getItem(slot))) {
                    free = slot;
                    break;
                }
            }
            if (free < 0) {
                return List.of();
            }
            chosen.add(free);
            result.add(free);
        }
        return result;
    }

    private boolean exactItem(ItemStack stack, byte[] expectedBytes) {
        if (stack == null || stack.getType().isAir()) {
            return false;
        }
        try {
            return MessageDigest.isEqual(
                    SellPayloadCodec.sha256(stack.serializeAsBytes()),
                    SellPayloadCodec.sha256(expectedBytes));
        } catch (RuntimeException exception) {
            return false;
        }
    }

    private MoneyAmount total(Session session) {
        long cents = 0L;
        for (Reservation reservation : session.reservationsBySource().values()) {
            cents = Math.addExact(cents, reservation.lineTotal().cents());
        }
        return MoneyAmount.ofCents(cents);
    }

    private List<Reservation> ordered(Session session) {
        return session.reservationsBySource().values().stream()
                .sorted(Comparator.comparingInt(Reservation::displaySlot)
                        .thenComparingInt(Reservation::sourceSlot))
                .toList();
    }

    private Optional<Session> sessionFrom(Inventory inventory) {
        if (!(inventory.getHolder(false) instanceof SellInventoryHolder holder)) {
            return Optional.empty();
        }
        return sessions.values().stream()
                .filter(session -> session.sessionId().equals(holder.sessionId())
                        && session.inventory() == inventory)
                .findFirst();
    }

    private boolean isSellView(Player player) {
        return player.getOpenInventory().getTopInventory().getHolder(false)
                instanceof SellInventoryHolder;
    }

    private void scheduleNativeInventoryResync(Player player, Session session) {
        if (session.inventoryResyncPending) return;
        session.inventoryResyncPending = true;
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            session.inventoryResyncPending = false;
            if (player.isOnline() && sessions.get(player.getUniqueId()) == session
                    && session.phase() == SessionPhase.RESERVING
                    && player.getOpenInventory().getTopInventory() == session.inventory()) {
                player.updateInventory();
            }
        });
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onNativeInventoryOpen(InventoryOpenEvent event) {
        Session session = sessionFrom(event.getInventory()).orElse(null);
        if (session != null && session.playerId().equals(event.getPlayer().getUniqueId())
                && BedrockClients.isBedrock(session.playerId())) {
            bedrockSellViews.put(session.playerId(), session.sessionId());
        }
    }

    /** Packet-safe: no Bukkit inventory access or Bedrock API calls here. */
    public boolean bedrockSellView(UUID playerId) {
        return bedrockSellViews.containsKey(playerId);
    }

    private void abortReservation(Player player) {
        Session session = sessions.get(player.getUniqueId());
        if (session == null) {
            return;
        }
        if (session.phase() == SessionPhase.RESERVING
                || session.phase() == SessionPhase.CLOSING) {
            restoreOpenNativeSession(
                    session, "PLAYER_DISCONNECTED", false, false);
        } else if (session.phase() == SessionPhase.PREPARING) {
            sessions.remove(session.playerId(), session);
            saleNavigations.remove(session.saleId());
        }
    }

    private void closeUncommittedSession(Session session) {
        discardCursorReservation(session);
        session.phase(SessionPhase.CLOSED);
        if (sessions.remove(session.playerId(), session)) {
            playerDataBarriers.remove(session.playerId());
        }
        clearClientReservationView(session);
    }

    private void finishNavigation(Session session) {
        SellNavigation navigation = session.saleId() == null
                ? new SellNavigation(
                        session.playerId(), session.origin(), session.returnAction())
                : saleNavigations.remove(session.saleId());
        scheduleNavigation(session.player(), navigation);
    }

    private void rememberNavigation(
            UUID saleId,
            Player player,
            EconomyUiOrigin origin,
            Runnable returnAction
    ) {
        if (origin != EconomyUiOrigin.DIRECT) {
            saleNavigations.put(
                    saleId,
                    new SellNavigation(player.getUniqueId(), origin, returnAction));
        }
    }

    private void finishNavigation(UUID saleId, Player player) {
        scheduleNavigation(player, saleNavigations.remove(saleId));
    }

    private void discardNavigations(UUID playerId) {
        saleNavigations.entrySet().removeIf(entry ->
                entry.getValue().playerId().equals(playerId));
    }

    private void scheduleNavigation(Player player, SellNavigation navigation) {
        if (navigation == null || navigation.origin() == EconomyUiOrigin.DIRECT
                || !accepting || !player.isOnline()
                || Bukkit.getPlayer(navigation.playerId()) != player
                || playerDataBarriers.contains(navigation.playerId())) {
            return;
        }
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (!accepting || !player.isOnline()
                    || Bukkit.getPlayer(navigation.playerId()) != player
                    || sessions.containsKey(navigation.playerId())
                    || playerDataBarriers.contains(navigation.playerId())
                    || recoverySaleId(player).isPresent()
                    || !EconomyUiNavigation.isOrdinaryPlayerView(player)) {
                return;
            }
            if (navigation.origin() == EconomyUiOrigin.MAIN_MENU) {
                plugin.openMainMenu(player);
            } else if (navigation.origin() == EconomyUiOrigin.AUCTION
                    && navigation.returnAction() != null) {
                navigation.returnAction().run();
            }
        });
    }

    private void scheduleInitialNavigation(
            Player player,
            EconomyUiOrigin origin,
            Runnable returnAction
    ) {
        if (origin == EconomyUiOrigin.DIRECT || !player.isOnline()) {
            return;
        }
        UUID playerId = player.getUniqueId();
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (!plugin.isEnabled() || !player.isOnline()
                    || Bukkit.getPlayer(playerId) != player
                    || sessions.containsKey(playerId)
                    || !EconomyUiNavigation.isOrdinaryPlayerView(player)) {
                return;
            }
            if (origin == EconomyUiOrigin.MAIN_MENU) {
                plugin.openMainMenu(player);
            } else if (origin == EconomyUiOrigin.AUCTION && returnAction != null) {
                returnAction.run();
            }
        });
    }

    private void publishClientReservationView(Session session) {
        clientReservationViews.put(
                session.playerId(),
                new SellClientReservationView(
                        session.sessionId(),
                        INVENTORY_SIZE,
                        session.reservationsBySource().keySet()));
    }

    private void clearClientReservationView(Session session) {
        clientReservationViews.computeIfPresent(
                session.playerId(),
                (ignored, current) -> current.sessionId().equals(session.sessionId())
                        ? null
                        : current);
        if (session.player().isOnline()) {
            session.player().updateInventory();
        }
    }

    private void unavailable(CommandSender sender) {
        message(
                sender,
                config == null
                        ? new SellMessage(
                                "<red>Selling is temporarily unavailable. Your items remain safe.",
                                SellMessageDelivery.ACTION_BAR)
                        : config.unavailableMessage(),
                Map.of());
    }

    private void message(
            CommandSender sender,
            SellMessage message,
            Map<String, String> replacements
    ) {
        if (message.delivery() == SellMessageDelivery.DISABLED
                || message.text().isBlank()) {
            return;
        }
        Map<String, String> tokens = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, String> replacement : replacements.entrySet()) {
            tokens.put("%" + replacement.getKey() + "%", replacement.getValue());
        }
        String rendered = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
                .plainText().serialize(ConfigText.parse(message.text(), tokens));
        if (sender instanceof Player player
                && !feedbackDeduplicator.shouldDeliver(
                        player.getUniqueId(),
                        message.delivery(),
                        rendered,
                        System.nanoTime())) {
            return;
        }
        net.kyori.adventure.text.Component component = ConfigText.parse(
                message.text(), tokens);
        SellFeedbackDispatcher.send(sender, message.delivery(), component);
    }

    private void sound(Player player, ConfiguredSound configuredSound) {
        configuredSound.play(player);
    }

    private void onMain(Runnable task) {
        if (!plugin.isEnabled()) {
            return;
        }
        plugin.getServer().getScheduler().runTask(plugin, task);
    }

    private void requirePrimaryThread() {
        if (!plugin.getServer().isPrimaryThread()) {
            throw new IllegalStateException("Sell inventory access must run on the Paper main thread.");
        }
    }

    private boolean empty(ItemStack stack) {
        return stack == null || stack.getType().isAir();
    }

    private String safe(String value) {
        if (value == null) {
            return "null";
        }
        String sanitized = value.replaceAll("[\\r\\n\\t]", " ");
        return sanitized.length() > 128 ? sanitized.substring(0, 128) : sanitized;
    }

    private enum SessionPhase {
        RESERVING,
        CLOSING,
        PREPARING,
        ESCROWING,
        CLOSED
    }

    private static final class SellHistorySession {
        private final UUID sessionId;
        private final Player player;
        private final Inventory inventory;
        private final EconomyUiOrigin origin;
        private List<SellMaterialTotals.Row> rows = List.of();
        private int receiptsScanned;
        private boolean complete = true;
        private int page;
        private boolean hasNext;
        private boolean loading;

        private SellHistorySession(
                UUID sessionId,
                Player player,
                Inventory inventory,
                EconomyUiOrigin origin
        ) {
            this.sessionId = sessionId;
            this.player = player;
            this.inventory = inventory;
            this.origin = origin;
        }

        UUID sessionId() { return sessionId; }
        Player player() { return player; }
        Inventory inventory() { return inventory; }
        EconomyUiOrigin origin() { return origin; }
        List<SellMaterialTotals.Row> rows() { return rows; }
        void rows(List<SellMaterialTotals.Row> rows) { this.rows = List.copyOf(rows); }
        int receiptsScanned() { return receiptsScanned; }
        void receiptsScanned(int scanned) { this.receiptsScanned = scanned; }
        boolean complete() { return complete; }
        void complete(boolean complete) { this.complete = complete; }
        int page() { return page; }
        void page(int page) { this.page = page; }
        boolean hasNext() { return hasNext; }
        void hasNext(boolean hasNext) { this.hasNext = hasNext; }
        boolean loading() { return loading; }
        void loading(boolean loading) { this.loading = loading; }
    }

    private static final class Session {
        private final UUID sessionId;
        private final Player player;
        private final Inventory inventory;
        private final SellPriceSnapshot prices;
        private final SellInventorySnapshot baseline;
        private final EconomyUiOrigin origin;
        private final Runnable returnAction;
        private final Map<Integer, Reservation> reservationsBySource =
                new LinkedHashMap<>();
        private SessionPhase phase = SessionPhase.RESERVING;
        private UUID saleId;
        private Integer cursorSourceSlot;
        private int shiftDoubleClickRawSlot = -1;
        private long shiftDoubleClickAtNanos;
        private boolean inventoryResyncPending;
        /** Cursor stack taken off a PLAYER close; see onInventoryClose. */
        private ItemStack parkedCursor;

        private Session(
                UUID sessionId,
                Player player,
                Inventory inventory,
                SellPriceSnapshot prices,
                SellInventorySnapshot baseline,
                EconomyUiOrigin origin,
                Runnable returnAction
        ) {
            this.sessionId = sessionId;
            this.player = player;
            this.inventory = inventory;
            this.prices = prices;
            this.baseline = Objects.requireNonNull(baseline, "baseline");
            this.origin = Objects.requireNonNull(origin, "origin");
            this.returnAction = returnAction;
        }

        private Session(
                UUID sessionId,
                Player player,
                Inventory inventory,
                SellPriceSnapshot prices
        ) {
            this(
                    sessionId,
                    player,
                    inventory,
                    prices,
                    SellInventorySnapshot.empty(),
                    EconomyUiOrigin.DIRECT,
                    null);
        }

        UUID sessionId() { return sessionId; }
        UUID playerId() { return player.getUniqueId(); }
        Player player() { return player; }
        Inventory inventory() { return inventory; }
        SellPriceSnapshot prices() { return prices; }
        SellInventorySnapshot baseline() { return baseline; }
        Map<Integer, Reservation> reservationsBySource() { return reservationsBySource; }
        SessionPhase phase() { return phase; }
        void phase(SessionPhase phase) { this.phase = phase; }
        void saleId(UUID saleId) { this.saleId = saleId; }
        UUID saleId() { return saleId; }
        Integer cursorSourceSlot() { return cursorSourceSlot; }
        void cursorSourceSlot(Integer cursorSourceSlot) {
            this.cursorSourceSlot = cursorSourceSlot;
            clearShiftDoubleClick();
        }
        void armShiftDoubleClick(int rawSlot, long nowNanos) {
            shiftDoubleClickRawSlot = rawSlot;
            shiftDoubleClickAtNanos = nowNanos;
        }
        boolean completesShiftDoubleClick(int rawSlot, long nowNanos) {
            long elapsed = nowNanos - shiftDoubleClickAtNanos;
            return rawSlot == shiftDoubleClickRawSlot
                    && elapsed >= 0L
                    && elapsed <= SHIFT_DOUBLE_CLICK_WINDOW_NANOS;
        }
        void clearShiftDoubleClick() {
            shiftDoubleClickRawSlot = -1;
            shiftDoubleClickAtNanos = 0L;
        }
        EconomyUiOrigin origin() { return origin; }
        Runnable returnAction() { return returnAction; }
        void parkCursor(ItemStack cursor) { parkedCursor = cursor.clone(); }
        /** Hands the parked cursor to exactly one caller; later calls get null. */
        ItemStack takeParkedCursor() {
            ItemStack taken = parkedCursor;
            parkedCursor = null;
            return taken;
        }
    }

    private record SellNavigation(
            UUID playerId,
            EconomyUiOrigin origin,
            Runnable returnAction
    ) {
        private SellNavigation {
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(origin, "origin");
        }
    }

    /** In-process link from a native sale to its journaled session and owner. */
    private record NativeSaleLink(UUID sessionId, UUID playerId) {
        private NativeSaleLink {
            Objects.requireNonNull(sessionId, "sessionId");
            Objects.requireNonNull(playerId, "playerId");
        }
    }

    private record ShulkerContentSelection(int slot, ItemStack item) {
        private ShulkerContentSelection {
            if (slot < 0 || slot >= 27 || emptyStatic(item)) {
                throw new IllegalArgumentException("Invalid selected shulker content.");
            }
            item = item.clone();
        }

        @Override
        public ItemStack item() {
            return item.clone();
        }
    }

    private record Reservation(
            int sourceSlot,
            int displaySlot,
            ItemStack snapshot,
            byte[] bytes,
            MoneyAmount unitPrice,
            MoneyAmount lineTotal
    ) {
        private Reservation {
            if (sourceSlot < 0 || sourceSlot >= 36
                    || displaySlot < -1 || displaySlot >= INVENTORY_SIZE) {
                throw new IllegalArgumentException("Invalid sell reservation slot.");
            }
            snapshot = snapshot.clone();
            bytes = bytes.clone();
        }

        private Reservation withDisplaySlot(int replacement) {
            return new Reservation(
                    sourceSlot, replacement, snapshot, bytes, unitPrice, lineTotal);
        }

        @Override
        public ItemStack snapshot() {
            return snapshot.clone();
        }

        @Override
        public byte[] bytes() {
            return bytes.clone();
        }
    }
}
