package com.shotzok.economy.auction;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.sound.ConfiguredSound;
import com.shotzok.core.text.ConfigText;
import com.shotzok.core.ui.EconomyUiNavigation;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.MoneyServiceState;
import com.shotzok.economy.money.ShotzokMoneyModule;
import com.shotzok.economy.sell.PlayerDataDurabilityVerifier;
import com.shotzok.economy.sell.PlayerDataFileDurabilityVerifier;
import com.shotzok.economy.sell.SellPriceSnapshot;
import com.shotzok.keyshop.provenance.KeyShopProvenanceService;
import com.shotzok.settings.ClientSupport;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitTask;

/**
 * Main-thread adapter for guarded listing creation and durable recovery.
 * Phase 5B presentation delegates to a controller whose RAM index is never
 * purchase authority.
 */
public final class ShotzokAuctionModule implements Listener {
    private static final String MARKER_ID = "shotzokcore:auction_recovery_id";
    private static final String MARKER_PHASE = "shotzokcore:auction_recovery_phase";
    private static final String MARKER_MANIFEST = "shotzokcore:auction_recovery_manifest";
    private static final String RELOAD_PERMISSION = "shotzokcore.auction.reload";

    private final ShotzokCorePlugin plugin;
    private final ShotzokMoneyModule moneyModule;
    private final KeyShopProvenanceService keyShopProvenance;
    /** Decides whether escrowed timed Keyshop gear has run out. */
    private final com.shotzok.keyshop.expiry.ExpiredGearReaper expiredGear;
    private final ClientSupport clientSupport;
    private final Supplier<Optional<SellPriceSnapshot>> sellPrices;
    private final AuctionConfigLoader configLoader;
    private final Map<UUID, Session> sessions = new HashMap<>();
    private final java.util.Set<UUID> barriers = new java.util.HashSet<>();
    private final java.util.Set<UUID> uncertainDeliveries = new java.util.HashSet<>();
    private final java.util.Set<UUID> receiptReconciliations = new java.util.HashSet<>();
    private final com.shotzok.core.PlayerInventoryBarrier inventoryGuard =
            new com.shotzok.core.PlayerInventoryBarrier(this::inventoryBlocked);
    private final AtomicBoolean expirationRunning = new AtomicBoolean();
    private final NamespacedKey markerIdKey;
    private final NamespacedKey markerPhaseKey;
    private final NamespacedKey markerManifestKey;
    private final NamespacedKey projectionControlKey;

    private AuctionConfig config;
    private AuctionEligibilityPolicy eligibility;
    private PlayerDataDurabilityVerifier verifier;
    private BukkitTask expirationTask;
    private AuctionPublicGuiController publicController;
    private volatile boolean accepting;
    private volatile long nextExpirationAttemptMillis;

    public ShotzokAuctionModule(
            ShotzokCorePlugin plugin,
            ShotzokMoneyModule moneyModule,
            KeyShopProvenanceService keyShopProvenance,
            ClientSupport clientSupport,
            Supplier<Optional<SellPriceSnapshot>> sellPrices
    ) {
        this.plugin = plugin;
        this.moneyModule = moneyModule;
        this.keyShopProvenance = keyShopProvenance;
        this.expiredGear = new com.shotzok.keyshop.expiry.ExpiredGearReaper(
                keyShopProvenance, plugin::notifyGearExpired);
        this.clientSupport = java.util.Objects.requireNonNull(clientSupport, "clientSupport");
        this.sellPrices = java.util.Objects.requireNonNull(sellPrices, "sellPrices");
        this.configLoader = new AuctionConfigLoader(plugin);
        this.markerIdKey = new NamespacedKey(plugin, "auction_recovery_id");
        this.markerPhaseKey = new NamespacedKey(plugin, "auction_recovery_phase");
        this.markerManifestKey = new NamespacedKey(plugin, "auction_recovery_manifest");
        this.projectionControlKey = new NamespacedKey(plugin, "sell_ui_control");
    }

    public void onEnable() {
        requirePrimaryThread();
        try {
            if (moneyModule.config().isEmpty()) {
                throw new IOException("Money configuration is unavailable.");
            }
            this.config = configLoader.load(
                    moneyModule.config().orElseThrow());
        } catch (IOException | RuntimeException exception) {
            plugin.getLogger().log(
                    Level.SEVERE,
                    "Auction House is unavailable because auction-house.yml failed validation.",
                    exception);
            return;
        }
        this.eligibility = new AuctionEligibilityPolicy(keyShopProvenance);
        if (!config.enabled()) {
            plugin.getLogger().info(
                    "Phase 5A Auction House backend is installed but player access is disabled "
                            + "until Phase 5B.");
            return;
        }
        List<World> worlds = plugin.getServer().getWorlds();
        if (worlds.isEmpty() || worlds.getFirst().getEnvironment() != World.Environment.NORMAL) {
            plugin.getLogger().severe(
                    "Auction House is unavailable because playerdata durability cannot be established.");
            return;
        }
        try {
            World primary = worlds.getFirst();
            this.verifier = new PlayerDataFileDurabilityVerifier(
                    plugin.getServer().getWorldContainer().toPath(),
                    primary.getWorldFolder().toPath().resolve("playerdata"),
                    Math.min(
                            moneyModule.config().orElseThrow().queueCapacity(),
                            1024),
                    plugin.getLogger());
        } catch (IOException | RuntimeException exception) {
            plugin.getLogger().log(
                    Level.SEVERE,
                    "Auction House playerdata verifier failed closed.",
                    exception);
            return;
        }
        accepting = true;
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getPluginManager().registerEvents(inventoryGuard, plugin);
        publicController = createPublicController(config);
        publicController.enable();
        scheduleExpirationTask(config);
        plugin.getServer().getScheduler().runTaskLater(
                plugin,
                () -> plugin.getServer().getOnlinePlayers().forEach(this::recoverPlayer),
                40L);
        plugin.getLogger().info(
                "Phase 5B Auction House is ENABLED; SQLite is authoritative and "
                        + "the bounded search index is presentation-only.");
    }

    public void onDisable() {
        requirePrimaryThread();
        accepting = false;
        org.bukkit.event.HandlerList.unregisterAll(inventoryGuard);
        if (publicController != null) {
            publicController.close();
            publicController = null;
        }
        if (expirationTask != null) {
            expirationTask.cancel();
            expirationTask = null;
        }
        sessions.clear();
        barriers.clear();
        expirationRunning.set(false);
        PlayerDataDurabilityVerifier current = verifier;
        verifier = null;
        if (current != null) {
            PlayerDataDurabilityVerifier.ShutdownResult result =
                    current.shutdown(config == null ? 5000 : config.shutdownTimeoutMillis());
            if (!result.clean() || result.abandonedTasks() > 0) {
                plugin.getLogger().severe(
                        "Auction playerdata verification did not drain cleanly; "
                                + "durable records remain recoverable after restart.");
            }
        }
        HandlerList.unregisterAll(this);
    }

    public boolean onCommand(CommandSender sender, String[] args) {
        requirePrimaryThread();
        if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
            reloadConfig(sender);
            return true;
        }
        boolean fromMainMenu = args.length >= 1 && args[0].equals("__menu");
        if (!(sender instanceof Player player)) {
            message(sender, AuctionMessageKey.PLAYER_ONLY, Map.of());
            return true;
        }
        if (config == null || !config.enabled() || !accepting) {
            message(player, AuctionMessageKey.BACKEND_DISABLED, Map.of());
            returnToMainMenuAfterFailure(player, fromMainMenu);
            return true;
        }
        if (!player.hasPermission(config.usePermission())) {
            message(player, AuctionMessageKey.NO_PERMISSION, Map.of());
            returnToMainMenuAfterFailure(player, fromMainMenu);
            return true;
        }
        AuctionPublicGuiController controller = publicController;
        if (controller != null) {
            controller.cancelSearchInput(player);
        }
        if (args.length > 0 && args[0].equalsIgnoreCase("sell")
                && args.length != 2) {
            message(player, AuctionMessageKey.INVALID_USAGE, Map.of());
            return true;
        }
        if (args.length != 2 || !args[0].equalsIgnoreCase("sell")) {
            return controller != null && controller.command(sender, args);
        }
        if (!player.hasPermission(config.sellPermission())) {
            message(player, AuctionMessageKey.NO_PERMISSION, Map.of());
            return true;
        }
        MoneyAmount price;
        try {
            price = AuctionPriceParser.parse(args[1]);
        } catch (IllegalArgumentException exception) {
            invalidPrice(player);
            return true;
        }
        if (price.compareTo(config.minimumPrice()) < 0
                || price.compareTo(config.maximumPrice()) > 0) {
            invalidPrice(player);
            return true;
        }
        if (sessions.containsKey(player.getUniqueId())
                || barriers.contains(player.getUniqueId())) {
            message(player, AuctionMessageKey.PREPARING, Map.of());
            return true;
        }
        ItemStack held = player.getInventory().getItemInMainHand();
        AuctionEligibilityPolicy.Result allowed =
                eligibility.evaluate(held, config.maximumSerializedItemBytes());
        if (!allowed.allowed()) {
            // The player only ever sees "Invalid item"; without this the owner
            // has no way to tell which of the checks actually refused it.
            plugin.getLogger().info(
                    "/ah sell refused " + held.getType() + " for "
                            + player.getName() + ": " + allowed.failureCode() + ".");
            message(player, AuctionMessageKey.INVALID_ITEM, Map.of());
            sound(player, config.sounds().failure());
            return true;
        }
        openConfirmation(player, held.clone(), price);
        return true;
    }

    public List<String> onTabComplete(CommandSender sender, String[] args) {
        List<String> suggestions = new ArrayList<>();
        if (args.length == 1 && sender.hasPermission(RELOAD_PERMISSION)
                && "reload".startsWith(args[0].toLowerCase(Locale.ROOT))) {
            suggestions.add("reload");
        }
        if (config != null && config.enabled() && sender instanceof Player) {
            AuctionPublicGuiController controller = publicController;
            if (controller != null) {
                suggestions.addAll(controller.tabComplete(sender, args));
            }
        }
        return suggestions.stream().distinct().toList();
    }

    private void reloadConfig(CommandSender sender) {
        if (!sender.hasPermission(RELOAD_PERMISSION)) {
            sender.sendMessage(ConfigText.parse("&cYou do not have permission."));
            return;
        }
        AuctionPublicGuiController previousController = publicController;
        if (config == null || !accepting || previousController == null) {
            sender.sendMessage(ConfigText.parse(
                    "&cAuction House is not active; fix auction-house.yml and restart."));
            return;
        }
        if (!sessions.isEmpty() || !barriers.isEmpty() || expirationRunning.get()
                || !previousController.reloadSafe()) {
            sender.sendMessage(ConfigText.parse(
                    "&eAuction House is processing a transaction. Try again shortly."));
            return;
        }

        AuctionConfig candidate;
        AuctionPublicGuiController replacement;
        try {
            candidate = configLoader.load(
                    moneyModule.config().orElseThrow(() -> new IOException(
                            "Money configuration is unavailable.")));
            if (candidate.enabled() != config.enabled()) {
                sender.sendMessage(ConfigText.parse(
                        "&eChanging Auction House enabled state requires a full restart."));
                return;
            }
            replacement = createPublicController(candidate);
        } catch (IOException | RuntimeException exception) {
            plugin.getLogger().log(Level.SEVERE,
                    "Auction reload rejected; the previous immutable config remains active.",
                    exception);
            sender.sendMessage(ConfigText.parse(
                    "&cAuction reload failed. The old config is still active; check console."));
            return;
        }

        AuctionConfig previousConfig = config;
        previousController.close();
        cancelExpirationTask();
        try {
            config = candidate;
            publicController = replacement;
            replacement.enable();
            scheduleExpirationTask(candidate);
            sender.sendMessage(ConfigText.parse("&aAuction House config reloaded safely."));
            plugin.getLogger().info(
                    "Auction House config reloaded; its RAM index is rebuilding from SQLite.");
        } catch (RuntimeException activationFailure) {
            plugin.getLogger().log(Level.SEVERE,
                    "Auction reload activation failed; restoring the previous config.",
                    activationFailure);
            try {
                replacement.close();
                config = previousConfig;
                publicController = createPublicController(previousConfig);
                publicController.enable();
                scheduleExpirationTask(previousConfig);
                sender.sendMessage(ConfigText.parse(
                        "&cAuction reload failed. The previous config was restored."));
            } catch (RuntimeException rollbackFailure) {
                accepting = false;
                publicController = null;
                plugin.getLogger().log(Level.SEVERE,
                        "Auction reload rollback failed; Auction House is fail-closed until restart.",
                        rollbackFailure);
                sender.sendMessage(ConfigText.parse(
                        "&cAuction reload failed closed. Restart the server before using /ah."));
            }
        }
    }

    private AuctionPublicGuiController createPublicController(AuctionConfig value) {
        return new AuctionPublicGuiController(
                plugin, moneyModule, this, value, projectionControlKey,
                clientSupport, sellPrices);
    }

    private void scheduleExpirationTask(AuctionConfig value) {
        expirationTask = plugin.getServer().getScheduler().runTaskTimer(
                plugin,
                this::queueExpirationBatch,
                value.workerIntervalTicks(),
                value.workerIntervalTicks());
    }

    private void cancelExpirationTask() {
        if (expirationTask != null) {
            expirationTask.cancel();
            expirationTask = null;
        }
    }

    public Optional<AuctionPersistenceService> service() {
        return moneyModule.auctionPersistence();
    }

    public CompletableFuture<AuctionPublicPage> publicPage(String query, int page, int size) {
        requirePrimaryThread();
        if (publicController == null) return CompletableFuture.failedFuture(new IllegalStateException("unavailable"));
        return publicController.publicPage(query, page, size);
    }

    private void returnToMainMenuAfterFailure(Player player, boolean fromMainMenu) {
        if (!fromMainMenu || !player.isOnline()) {
            return;
        }
        UUID playerId = player.getUniqueId();
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (plugin.isEnabled() && player.isOnline()
                    && Bukkit.getPlayer(playerId) == player
                    && EconomyUiNavigation.isOrdinaryPlayerView(player)) {
                plugin.openMainMenu(player);
            }
        });
    }

    /**
     * Main-thread presentation invalidation after an authoritative operator
     * transition. The RAM index remains display-only and is updated only after
     * the durable SQLite commit has been acknowledged.
     */
    public void operatorListingChanged(UUID listingId) {
        requirePrimaryThread();
        AuctionPublicGuiController controller = publicController;
        if (controller != null) {
            controller.removed(Objects.requireNonNull(listingId, "listingId"));
        }
    }

    private void openConfirmation(Player player, ItemStack snapshot, MoneyAmount price) {
        UUID sessionId = UUID.randomUUID();
        AuctionConfirmationHolder holder = new AuctionConfirmationHolder(sessionId);
        Inventory inventory = Bukkit.createInventory(
                holder,
                27,
                ConfigText.parse(config.confirmationTitle()));
        holder.attach(inventory);
        ItemStack preview = snapshot.clone();
        preview.editPersistentDataContainer(data -> data.set(
                projectionControlKey,
                PersistentDataType.BYTE,
                (byte) 1));
        inventory.setItem(config.previewSlot(), preview);
        Map<String, String> placeholders = Map.of(
                "%price%", AuctionItemPresentation.compactMoney(price),
                "%duration%", durationText(config.listingDuration(player::hasPermission), config.browse().listingDisplay()));
        inventory.setItem(
                config.confirmSlot(),
                button(config.confirmButton(), placeholders));
        inventory.setItem(
                config.cancelSlot(),
                button(config.cancelButton(), placeholders));
        sessions.put(
                player.getUniqueId(),
                new Session(sessionId, player, snapshot, price, inventory, new AtomicBoolean()));
        player.openInventory(inventory);
        sound(player, config.sounds().navigate());
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        // The confirmation screen holds a clone of the item being listed. It is
        // never a real container: every click on a view whose top inventory is
        // a confirmation is cancelled, whether or not its session still exists,
        // so an abandoned screen can never hand that clone out.
        if (confirmationView(event.getView().getTopInventory())) {
            event.setCancelled(true);
        }
        Session session = sessions.get(player.getUniqueId());
        if (session == null) {
            if (barriers.contains(player.getUniqueId())) {
                event.setCancelled(true);
            }
            return;
        }
        if (event.getView().getTopInventory() != session.inventory()) {
            return;
        }
        event.setCancelled(true);
        if (event.getClickedInventory() != session.inventory()) {
            return;
        }
        if (event.getSlot() == config.cancelSlot()) {
            sessions.remove(player.getUniqueId(), session);
            sound(player, config.sounds().cancel());
            player.closeInventory();
            return;
        }
        if (event.getSlot() == config.confirmSlot()
                && session.processing().compareAndSet(false, true)) {
            sound(player, config.sounds().confirm());
            beginPreparation(session);
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (confirmationView(event.getView().getTopInventory())
                || event.getWhoClicked() instanceof Player player
                && (sessions.containsKey(player.getUniqueId())
                || barriers.contains(player.getUniqueId()))) {
            event.setCancelled(true);
        }
    }

    static boolean confirmationView(Inventory top) {
        return top != null && top.getHolder() instanceof AuctionConfirmationHolder;
    }

    @EventHandler
    public void onOpen(InventoryOpenEvent event) {
        if (event.getPlayer() instanceof Player player
                && barriers.contains(player.getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = org.bukkit.event.EventPriority.MONITOR, ignoreCancelled = true)
    public void onAnalyticsBrowse(InventoryOpenEvent event) {
        if (event.getPlayer() instanceof Player player && event.getInventory().getHolder(false) instanceof AuctionGuiHolder)
            plugin.analyticsAction(player, "auction-opened");
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (confirmationView(event.getInventory())) {
            // Display-only contents: nothing in a confirmation screen may ever
            // be returned to the player when it closes.
            event.getInventory().clear();
        }
        if (event.getPlayer() instanceof Player player) {
            Session session = sessions.get(player.getUniqueId());
            if (session != null && session.inventory() == event.getInventory()
                    && !session.processing().get()) {
                sessions.remove(player.getUniqueId(), session);
            }
        }
    }

    @EventHandler
    public void onDrop(PlayerDropItemEvent event) {
        if (barriers.contains(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onHeldSlot(PlayerItemHeldEvent event) {
        if (barriers.contains(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onSwap(PlayerSwapHandItemsEvent event) {
        if (barriers.contains(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent event) {
        if (barriers.contains(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onPickup(EntityPickupItemEvent event) {
        if (event.getEntity() instanceof Player player
                && barriers.contains(player.getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player player
                && barriers.contains(player.getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onTeleport(PlayerTeleportEvent event) {
        if (barriers.contains(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        sessions.remove(event.getPlayer().getUniqueId());
        receiptReconciliations.remove(event.getPlayer().getUniqueId());
        if (!uncertainDeliveries.contains(event.getPlayer().getUniqueId())) {
            barriers.remove(event.getPlayer().getUniqueId());
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        recoverPlayer(event.getPlayer());
    }

    private void beginPreparation(Session session) {
        Player player = session.player();
        sessions.remove(player.getUniqueId(), session);
        // Closed before any early return: once the session is gone nothing
        // else owns the confirmation screen, and it must not stay open.
        player.closeInventory();
        if (inventoryBlocked(player.getUniqueId()) || plugin.hasEventInventory(player.getUniqueId())
                || plugin.hasShopInventoryTransfer(player.getUniqueId()) || plugin.hasBankInventoryTransfer(player.getUniqueId())
                || plugin.hasSellInventoryTransfer(player.getUniqueId())) {
            message(player, AuctionMessageKey.RETAINED, Map.of());
            return;
        }
        if (auctionMarkerPresent(player)) {
            // The playerdata marker has one slot. An older listing or claim
            // must be reconciled before a new one may write it.
            moneyModule.auctionPersistence().ifPresent(persistence -> reconcileMarker(player, persistence));
            message(player, AuctionMessageKey.RETAINED, Map.of());
            return;
        }
        barriers.add(player.getUniqueId());
        ItemStack current = player.getInventory().getItemInMainHand();
        if (!exact(current, session.snapshot())) {
            barriers.remove(player.getUniqueId());
            message(player, AuctionMessageKey.RETAINED, Map.of());
            return;
        }
        byte[] bytes = session.snapshot().serializeAsBytes();
        try {
            ItemStack restored = ItemStack.deserializeBytes(bytes);
            if (!session.snapshot().equals(restored)) {
                barriers.remove(player.getUniqueId());
                message(player, AuctionMessageKey.INVALID_ITEM, Map.of());
                return;
            }
        } catch (RuntimeException exception) {
            barriers.remove(player.getUniqueId());
            message(player, AuctionMessageKey.INVALID_ITEM, Map.of());
            return;
        }
        byte[] fingerprint = sha256(bytes);
        UUID listingId = UUID.randomUUID();
        Instant created = Instant.now();
        AuctionPreparedListing prepared = new AuctionPreparedListing(
                listingId,
                player.getUniqueId(),
                session.price(),
                session.snapshot().getType().getKey().toString(),
                session.snapshot().getAmount(),
                1,
                Bukkit.getUnsafe().getDataVersion(),
                bytes,
                fingerprint,
                created,
                created.plus(config.listingDuration(player::hasPermission)));
        message(player, AuctionMessageKey.PREPARING, Map.of());
        AuctionPersistenceService persistence =
                moneyModule.auctionPersistence().orElse(null);
        if (persistence == null
                || moneyModule.service().map(value -> value.state())
                .orElse(MoneyServiceState.FAILED) != MoneyServiceState.READY) {
            barriers.remove(player.getUniqueId());
            message(player, AuctionMessageKey.STORAGE_UNAVAILABLE, Map.of());
            return;
        }
        int maximumActiveListings = config.maximumActiveListings(player::hasPermission);
        persistence.prepare(prepared, maximumActiveListings)
                .whenComplete((result, failure) -> onMain(() -> {
                    Player currentPlayer = currentPlayer(player);
                    if (failure != null || result == null
                            || (result.status() != AuctionStorageStatus.APPLIED
                            && result.status() != AuctionStorageStatus.ALREADY_APPLIED)) {
                        barriers.remove(player.getUniqueId());
                        message(
                                player,
                                result != null
                                        && result.status() == AuctionStorageStatus.ACTIVE_LIMIT_REACHED
                                        ? limitReachedMessage(maximumActiveListings)
                                        : AuctionMessageKey.RETAINED,
                                Map.of());
                        return;
                    }
                    if (currentPlayer == null
                            || auctionMarkerPresent(currentPlayer)
                            || !exact(
                            currentPlayer.getInventory().getItemInMainHand(),
                            session.snapshot())) {
                        barriers.remove(player.getUniqueId());
                        plugin.getLogger().severe(
                                "Auction listing " + listingId
                                        + " remains PREPARING because item retention "
                                        + "could not be proven.");
                        return;
                    }
                    currentPlayer.getInventory().setItemInMainHand(null);
                    setMarker(currentPlayer, listingId, "AUCTION_ESCROWED", fingerprint);
                    currentPlayer.saveData();
                    verify(
                            currentPlayer,
                            listingId,
                            "AUCTION_ESCROWED",
                            fingerprint,
                            verification -> {
                                if (!verification.verified()) {
                                    if (!currentPlayer.isOnline()) {
                                        barriers.remove(currentPlayer.getUniqueId());
                                        plugin.getLogger().warning(
                                                "Auction listing " + listingId
                                                        + " remains PREPARING for login recovery.");
                                        return;
                                    }
                                    proveRetainedAndAbort(
                                            currentPlayer,
                                            listingId,
                                            session.snapshot(),
                                            fingerprint,
                                            persistence);
                                    return;
                                }
                                persistence.activate(listingId, fingerprint)
                                        .whenComplete((activated, activationFailure) ->
                                                onMain(() -> finishActivation(
                                                        currentPlayer,
                                                        listingId,
                                                        fingerprint,
                                                        session.price(),
                                                        activated,
                                                        activationFailure)));
                            });
                }));
    }

    private void finishActivation(
            Player player,
            UUID listingId,
            byte[] fingerprint,
            MoneyAmount price,
            AuctionStorageResult result,
            Throwable failure
    ) {
        if (applied(result, failure)) {
            if (player.isOnline()
                    && clearMarkerIfNames(player, listingId, fingerprint)) {
                player.saveData();
            }
            barriers.remove(player.getUniqueId());
            if (player.isOnline()) {
                message(player, AuctionMessageKey.LISTED, Map.of(
                        "%price%", AuctionItemPresentation.compactMoney(price)));
                sound(player, config.sounds().success());
            }
            AuctionPublicGuiController controller = publicController;
            result.listing().ifPresent(listing -> {
                if (controller != null) {
                    controller.indexed(listing);
                }
            });
            return;
        }
        /*
         * The item has left the inventory and the ESCROWED marker is the only
         * proof of where it went. Releasing the player here would let the next
         * listing or claim overwrite that marker, so the player stays held (as
         * for an uncertain delivery) and the marker is reconciled against
         * SQLite now, and again on reconnect/restart if SQLite is unreachable.
         */
        uncertainDeliveries.add(player.getUniqueId());
        barriers.add(player.getUniqueId());
        plugin.getLogger().severe(
                "Auction listing " + listingId
                        + " remains durably recoverable after activation uncertainty ("
                        + (result == null ? "no result" : result.status()) + ").");
        message(player, AuctionMessageKey.STORAGE_UNAVAILABLE, Map.of());
        if (currentPlayer(player) != null) {
            moneyModule.auctionPersistence().ifPresent(
                    persistence -> reconcileMarker(player, persistence));
        }
    }

    private static boolean applied(AuctionStorageResult result, Throwable failure) {
        return failure == null && result != null
                && (result.status() == AuctionStorageStatus.APPLIED
                || result.status() == AuctionStorageStatus.ALREADY_APPLIED);
    }

    private void recoverPlayer(Player player) {
        AuctionPersistenceService persistence =
                moneyModule.auctionPersistence().orElse(null);
        if (!accepting || persistence == null) {
            return;
        }
        if (auctionMarkerPresent(player)) {
            // Whatever the marker names is settled first; it is the only
            // evidence of an item that left or entered the inventory.
            reconcileMarker(player, persistence);
            return;
        }
        if (inventoryBlocked(player.getUniqueId()) || plugin.hasEventInventory(player.getUniqueId())
                || plugin.hasBankInventoryTransfer(player.getUniqueId())) return;
        deliverSellerNotifications(player, persistence);
        persistence.listings(
                player.getUniqueId(),
                AuctionListingState.PREPARING,
                0L,
                100).whenComplete((listings, failure) -> onMain(() -> {
                    if (failure != null || listings == null) {
                        return;
                    }
                    recoverPreparing(player, new ArrayList<>(listings), 0, persistence);
                }));
    }

    void deliverSellerNotifications(
            Player player,
            AuctionPersistenceService persistence
    ) {
        persistence.notifications(player.getUniqueId(), 100)
                .whenComplete((notifications, failure) -> {
                    if (failure != null || notifications == null) {
                        return;
                    }
                    for (AuctionSellerNotificationSnapshot notification : notifications) {
                        persistence.acknowledgeNotification(
                                notification.notificationId(),
                                player.getUniqueId()).whenComplete((acknowledged, ackFailure) ->
                                onMain(() -> {
                                    Player current = currentPlayer(player);
                                    if (current != null && ackFailure == null
                                            && acknowledged != null
                                            && acknowledged.status()
                                            == AuctionStorageStatus.APPLIED
                                            && plugin.auctionSoldNotifications(
                                            current.getUniqueId())) {
                                        message(
                                                current,
                                                AuctionMessageKey.SOLD_NOTIFICATION,
                                                Map.of(
                                                        "%price%",
                                                        AuctionItemPresentation.compactMoney(
                                                                notification.received())));
                                    }
                                }));
                    }
                });
    }

    private void recoverPreparing(
            Player player,
            List<AuctionListingSnapshot> listings,
            int index,
            AuctionPersistenceService persistence
    ) {
        if (currentPlayer(player) == null) return;
        if (auctionMarkerPresent(player)) {
            // An escrow marker is settled by reconcileMarker, the one place
            // that decides what a marker means; it resumes recovery after.
            reconcileMarker(player, persistence);
            return;
        }
        if (inventoryBlocked(player.getUniqueId())) return;
        if (index >= listings.size()) {
            recoverClaims(player, persistence);
            return;
        }
        AuctionListingSnapshot listing = listings.get(index);
        if (inventoryContains(player, listing.itemBytes())) {
            proveExistingRetentionAndAbort(
                    player,
                    listing,
                    persistence,
                    () -> recoverPreparing(player, listings, index + 1, persistence));
            return;
        }
        // The ambiguous listing stays held in PREPARING for an operator; it
        // must not stop the seller's other PREPARING rows or their claims
        // from being recovered.
        plugin.getLogger().severe(
                "Auction listing " + listing.listingId()
                        + " is ambiguous and remains fail-closed in PREPARING.");
        recoverPreparing(player, listings, index + 1, persistence);
    }

    /** Shared with the public GUI so Browse and purchase agree on expiry. */
    com.shotzok.keyshop.expiry.ExpiredGearReaper expiredGear() {
        return expiredGear;
    }

    void recoverClaims(Player player, AuctionPersistenceService persistence) {
        persistence.claims(player.getUniqueId(), 100)
                .whenComplete((claims, failure) -> onMain(() -> {
                    if (failure != null || claims == null || claims.isEmpty()) {
                        return;
                    }
                    if (currentPlayer(player) == null) return;
                    AuctionDeliverySnapshot next = claims.stream()
                            .filter(claim -> markerPhase(player, claim.deliveryId(), claim.itemSha256()).isPresent())
                            .findFirst().orElse(claims.getFirst());
                    deliverClaim(player, next, persistence);
                }));
    }

    void deliverClaim(
            Player player,
            AuctionDeliverySnapshot claim,
            AuctionPersistenceService persistence
    ) {
        deliverClaim(player, claim, persistence, true, true, () -> {
        });
    }

    void deliverClaim(
            Player player,
            AuctionDeliverySnapshot claim,
            AuctionPersistenceService persistence,
            Runnable completion
    ) {
        deliverClaim(player, claim, persistence, false, true, completion);
    }

    /**
     * Hands over an item the player has just bought.
     *
     * <p>Identical to a claim except that it stays silent: the purchase flow
     * plays its own sound and sends its own message, so announcing the delivery
     * as well made a single purchase fire both the purchase and the claim
     * sound. Claiming the same item later from the claims menu still announces
     * normally.
     */
    void deliverPurchase(
            Player player,
            AuctionDeliverySnapshot delivery,
            AuctionPersistenceService persistence,
            Runnable completion
    ) {
        deliverClaim(player, delivery, persistence, true, false, completion);
    }

    private void deliverClaim(
            Player player,
            AuctionDeliverySnapshot claim,
            AuctionPersistenceService persistence,
            boolean continueRecovery,
            boolean announceClaim,
            Runnable completion
    ) {
        Objects.requireNonNull(completion, "completion");
        if (currentPlayer(player) == null) {
            /*
             * A callback that outlived its connection (a cancel or purchase
             * that committed after the player left) must not acquire a
             * barrier: onQuit has already released this connection's guards,
             * so nothing would ever release a new one and the next login would
             * be frozen. The claim stays in SQLite for login recovery.
             */
            completion.run();
            return;
        }
        if (inventoryBlocked(player.getUniqueId()) || plugin.hasEventInventory(player.getUniqueId())
                || plugin.hasShopInventoryTransfer(player.getUniqueId()) || plugin.hasBankInventoryTransfer(player.getUniqueId())
                || plugin.hasSellInventoryTransfer(player.getUniqueId())) {
            completion.run();
            return;
        }
        String phase = claim.kind() == AuctionDeliveryKind.BUYER_PURCHASE
                ? "AUCTION_DELIVERED" : "AUCTION_RECLAIMED";
        if (auctionMarkerPresent(player)
                && markerPhase(player, claim.deliveryId(), claim.itemSha256()).filter(phase::equals).isEmpty()) {
            // Any other listing or delivery still owns the single marker slot.
            reconcileMarker(player, persistence);
            completion.run();
            return;
        }
        if (markerPhase(player, claim.deliveryId(), claim.itemSha256())
                .filter(phase::equals)
                .isPresent()) {
            UUID priorLease = claim.leaseToken().orElse(null);
            if (priorLease == null) {
                plugin.getLogger().severe(
                        "Auction delivery marker exists without a durable lease for "
                                + claim.deliveryId() + ".");
                completion.run();
                return;
            }
            barriers.add(player.getUniqueId());
            verify(
                    player,
                    claim.deliveryId(),
                    phase,
                    claim.itemSha256(),
                    checked -> {
                        if (!checked.verified()) {
                            uncertainDeliveries.add(player.getUniqueId());
                            plugin.getLogger().severe(
                                    "Auction delivery " + claim.deliveryId()
                                            + " marker could not be proven; recovery is blocked.");
                            completion.run();
                            return;
                        }
                        completeProvenDelivery(
                                player,
                                claim,
                                priorLease,
                                phase,
                                persistence,
                                continueRecovery,
                                announceClaim,
                                true,
                                completion);
                    });
            return;
        }
        if (claim.state() != AuctionDeliveryState.PENDING
                && claim.state() != AuctionDeliveryState.LEASED) {
            // A DELIVERED (or unknown) snapshot is never deliverable, however
            // it reached us: a stale Claimable row or a cancel replay.
            plugin.getLogger().warning(
                    "Auction delivery " + claim.deliveryId() + " is " + claim.state()
                            + " and was not handed out again.");
            completion.run();
            return;
        }
        ItemStack plannedItem;
        try {
            plannedItem = ItemStack.deserializeBytes(claim.itemBytes());
        } catch (RuntimeException exception) {
            plugin.getLogger().log(
                    Level.SEVERE,
                    "Auction delivery item is unreadable; claim remains fail-closed.",
                    exception);
            completion.run();
            return;
        }
        /*
         * Timed Keyshop gear can run out while it sits in escrow. There is
         * nothing to hand over in that case, so a full inventory must not stop
         * the claim: leaving it PENDING forever would strand a delivery the
         * ledger can never complete.
         */
        boolean expiredInEscrow = expiredGear.expired(plannedItem);
        if (!expiredInEscrow
                && AuctionInventoryPlan.create(player.getInventory(), plannedItem) == null) {
            completion.run();
            return;
        }
        barriers.add(player.getUniqueId());
        /*
         * SQLite decides, never the snapshot. A LEASED snapshot re-presents its
         * own token: leaseDelivery answers ALREADY_APPLIED only while the row is
         * still LEASED to that exact token, and ILLEGAL_STATE once it has been
         * DELIVERED. A snapshot read before an earlier click finished can
         * therefore never hand the same item out twice.
         */
        UUID lease = claim.leaseToken().orElseGet(UUID::randomUUID);
        persistence.leaseDelivery(
                claim.deliveryId(),
                player.getUniqueId(),
                lease).whenComplete((leased, failure) -> onMain(() -> {
            if (currentPlayer(player) == null) {
                // A callback for a departed connection must never write to its replacement.
                // Nothing was inserted yet, so the claim stays PENDING/LEASED for recovery.
                releaseDepartedBarrier(player);
                return;
            }
            AuctionDeliverySnapshot durable = leased == null
                    ? null : leased.delivery().orElse(null);
            if (!applied(leased, failure) || durable == null
                    || !durable.deliveryId().equals(claim.deliveryId())
                    || durable.state() != AuctionDeliveryState.LEASED
                    || durable.leaseToken().filter(lease::equals).isEmpty()) {
                barriers.remove(player.getUniqueId());
                completion.run();
                return;
            }
            ItemStack item;
            try {
                item = ItemStack.deserializeBytes(durable.itemBytes());
            } catch (RuntimeException exception) {
                barriers.remove(player.getUniqueId());
                plugin.getLogger().log(
                        Level.SEVERE,
                        "Auction delivery item is unreadable; claim remains fail-closed.",
                        exception);
                completion.run();
                return;
            }
            /*
             * Re-tested against the durable bytes rather than trusting the
             * snapshot read before the lease. Nothing is inserted and no
             * playerdata marker is written: the marker exists to prove an item
             * reached the player's file before SQLite calls it delivered, and
             * there is no item. completeDelivery derives its proof from the
             * delivery row itself, so the saga still closes legally. A crash
             * before that commit simply leaves the claim LEASED and it is
             * discarded again on the next attempt.
             */
            if (expiredGear.expired(item)) {
                plugin.getLogger().info(
                        "Auction delivery " + durable.deliveryId()
                                + " held timed Keyshop gear that expired in escrow; the "
                                + "claim was closed without handing anything over.");
                expiredGear.announce(player, item);
                completeProvenDelivery(
                        player,
                        durable,
                        lease,
                        phase,
                        persistence,
                        continueRecovery,
                        false,
                        false,
                        completion);
                return;
            }
            AuctionInventoryPlan plan =
                    AuctionInventoryPlan.create(player.getInventory(), item);
            if (plan == null || auctionMarkerPresent(player)) {
                // Still LEASED: the next attempt re-presents the same token.
                barriers.remove(player.getUniqueId());
                completion.run();
                return;
            }
            uncertainDeliveries.add(player.getUniqueId());
            plan.apply(player.getInventory());
            setMarker(player, durable.deliveryId(), phase, durable.itemSha256());
            player.saveData();
            verify(
                    player,
                    durable.deliveryId(),
                    phase,
                    durable.itemSha256(),
                    checked -> {
                        if (!checked.verified()) {
                            uncertainDeliveries.add(player.getUniqueId());
                            plugin.getLogger().severe(
                                    "Auction delivery " + durable.deliveryId()
                                            + " remains LEASED until reconnect/restart reconciliation.");
                            completion.run();
                            return;
                        }
                        completeProvenDelivery(
                                player,
                                durable,
                                lease,
                                phase,
                                persistence,
                                continueRecovery,
                                announceClaim,
                                true,
                                completion);
                    });
        }));
    }

    private void completeProvenDelivery(
            Player player,
            AuctionDeliverySnapshot delivery,
            UUID lease,
            String phase,
            AuctionPersistenceService persistence,
            boolean continueRecovery,
            boolean announceClaim,
            boolean itemPlaced,
            Runnable completion
    ) {
        persistence.completeDelivery(
                delivery.deliveryId(),
                player.getUniqueId(),
                lease,
                recoveryProof(delivery.deliveryId(), delivery.itemSha256(), phase))
                .whenComplete((completed, completionFailure) -> onMain(() -> {
                    if (currentPlayer(player) == null) {
                        releaseDepartedBarrier(player);
                        return;
                    }
                    if (applied(completed, completionFailure)) {
                        if (player.isOnline() && clearMarkerIfNames(
                                player, delivery.deliveryId(), delivery.itemSha256())) {
                            player.saveData();
                        }
                        uncertainDeliveries.remove(player.getUniqueId());
                        barriers.remove(player.getUniqueId());
                        if (player.isOnline()) {
                            if (continueRecovery) {
                                recoverClaims(player, persistence);
                            }
                            if (announceClaim) {
                                message(player, AuctionMessageKey.CLAIMED, Map.of());
                                sound(player, config.sounds().claim());
                            }
                        }
                        completion.run();
                        return;
                    }
                    if (!itemPlaced) {
                        /*
                         * Expired escrow gear: nothing entered the inventory and
                         * no playerdata marker was written, so login recovery has
                         * nothing to reconcile and a held player would stay
                         * frozen until restart. The row stays LEASED to this
                         * token; the next claim attempt or login recovery
                         * re-presents it and replays completeDelivery
                         * idempotently. No item exists to lose.
                         */
                        plugin.getLogger().warning(
                                "Auction delivery " + delivery.deliveryId()
                                        + " (expired escrow gear) could not be closed ("
                                        + (completed == null ? "no result" : completed.status())
                                        + "); it stays LEASED and is retried on the next attempt.");
                        releaseBarrier(player.getUniqueId());
                        completion.run();
                        return;
                    }
                    uncertainDeliveries.add(player.getUniqueId());
                    completion.run();
                }));
    }

    private void proveRetainedAndAbort(
            Player player,
            UUID listingId,
            ItemStack item,
            byte[] fingerprint,
            AuctionPersistenceService persistence
    ) {
        if (!restoreIfPossible(player, item)) {
            barriers.remove(player.getUniqueId());
            plugin.getLogger().severe(
                    "Auction listing " + listingId
                            + " remains PREPARING because its item could not be restored.");
            return;
        }
        setMarker(player, listingId, "AUCTION_RETAINED", fingerprint);
        player.saveData();
        verify(
                player,
                listingId,
                "AUCTION_RETAINED",
                fingerprint,
                checked -> {
                    if (!checked.verified()) {
                        barriers.remove(player.getUniqueId());
                        plugin.getLogger().severe(
                                "Auction listing " + listingId
                                        + " remains PREPARING because retained playerdata "
                                        + "could not be proven.");
                        return;
                    }
                    persistence.abortPreparation(
                            listingId,
                            player.getUniqueId(),
                            fingerprint).whenComplete((aborted, failure) ->
                            onMain(() -> {
                                if (applied(aborted, failure)) {
                                    if (clearMarkerIfNames(player, listingId, fingerprint)) {
                                        player.saveData();
                                    }
                                    message(player, AuctionMessageKey.RETAINED, Map.of());
                                }
                                barriers.remove(player.getUniqueId());
                            }));
                });
    }

    private void proveExistingRetentionAndAbort(
            Player player,
            AuctionListingSnapshot listing,
            AuctionPersistenceService persistence,
            Runnable continuation
    ) {
        if (auctionMarkerPresent(player)) {
            reconcileMarker(player, persistence);
            return;
        }
        setMarker(
                player,
                listing.listingId(),
                "AUCTION_RETAINED",
                listing.itemSha256());
        player.saveData();
        verify(
                player,
                listing.listingId(),
                "AUCTION_RETAINED",
                listing.itemSha256(),
                checked -> {
                    if (!checked.verified()) {
                        plugin.getLogger().severe(
                                "Auction listing " + listing.listingId()
                                        + " retained item could not be proven.");
                        return;
                    }
                    persistence.abortPreparation(
                            listing.listingId(),
                            player.getUniqueId(),
                            listing.itemSha256()).whenComplete((aborted, failure) ->
                            onMain(() -> {
                                if (currentPlayer(player) != null
                                        && applied(aborted, failure)) {
                                    if (clearMarkerIfNames(
                                            player, listing.listingId(), listing.itemSha256())) {
                                        player.saveData();
                                    }
                                    continuation.run();
                                }
                            }));
                });
    }

    private void queueExpirationBatch() {
        AuctionPersistenceService persistence =
                moneyModule.auctionPersistence().orElse(null);
        long now = System.currentTimeMillis();
        if (!accepting || persistence == null
                || now < nextExpirationAttemptMillis
                || !expirationRunning.compareAndSet(false, true)) {
            return;
        }
        persistence.expire(Instant.now(), config.workerBatchSize())
                .whenComplete((expired, failure) -> {
                    if (failure != null) {
                        nextExpirationAttemptMillis = Math.max(
                                0L,
                                System.currentTimeMillis()
                                        + config.workerFailureBackoffTicks() * 50L);
                        plugin.getLogger().log(
                                Level.WARNING,
                                "Auction expiration batch failed; it will retry after backoff.",
                                failure);
                    } else {
                        nextExpirationAttemptMillis = 0L;
                        AuctionPublicGuiController controller = publicController;
                        if (controller != null && expired != null) {
                            expired.forEach(result ->
                                    result.listing().ifPresent(listing ->
                                            controller.removed(listing.listingId())));
                        }
                    }
                    expirationRunning.set(false);
                });
    }

    private void verify(
            Player player,
            UUID identity,
            String phase,
            byte[] manifest,
            java.util.function.Consumer<PlayerDataDurabilityVerifier.Result> continuation
    ) {
        PlayerDataDurabilityVerifier current = verifier;
        if (current == null) {
            continuation.accept(new PlayerDataDurabilityVerifier.Result(
                    PlayerDataDurabilityVerifier.Status.UNAVAILABLE,
                    "VERIFIER_UNAVAILABLE"));
            return;
        }
        PlayerDataDurabilityVerifier.Marker marker =
                new PlayerDataDurabilityVerifier.Marker(
                        identity,
                        phase,
                        manifest,
                        MARKER_ID,
                        MARKER_PHASE,
                        MARKER_MANIFEST);
        current.verify(player.getUniqueId(), marker)
                .whenComplete((result, failure) -> onMain(() -> {
                    if (currentPlayer(player) == null) {
                        releaseDepartedBarrier(player);
                        return;
                    }
                    continuation.accept(
                        failure == null && result != null
                                ? result
                                : new PlayerDataDurabilityVerifier.Result(
                                        PlayerDataDurabilityVerifier.Status.UNAVAILABLE,
                                        "VERIFICATION_FAILURE"));
                }));
    }

    /**
     * True while any part of the single auction playerdata marker is present,
     * whatever its phase. No new marker may be written until it is reconciled.
     */
    private boolean auctionMarkerPresent(Player player) {
        PersistentDataContainer data = player.getPersistentDataContainer();
        return data.get(markerPhaseKey, PersistentDataType.STRING) != null
                || data.get(markerIdKey, PersistentDataType.STRING) != null
                || data.get(markerManifestKey, PersistentDataType.BYTE_ARRAY) != null;
    }

    /** The one place that decides what a present marker means. */
    private void reconcileMarker(Player player, AuctionPersistenceService persistence) {
        String phase = player.getPersistentDataContainer()
                .get(markerPhaseKey, PersistentDataType.STRING);
        if ("AUCTION_DELIVERED".equals(phase) || "AUCTION_RECLAIMED".equals(phase)) {
            reconcileDeliveryReceipt(player, persistence);
        } else {
            reconcileEscrowMarker(player, persistence);
        }
    }

    /**
     * Settles an {@code AUCTION_ESCROWED} or {@code AUCTION_RETAINED} marker
     * against the exact listing it names. The marker is cleared only once
     * SQLite agrees with it; anything else keeps the player held, exactly like
     * an uncertain delivery, until reconnect/restart retries.
     */
    private void reconcileEscrowMarker(Player player, AuctionPersistenceService persistence) {
        UUID owner = player.getUniqueId();
        if (!receiptReconciliations.add(owner)) return;
        barriers.add(owner);
        PersistentDataContainer data = player.getPersistentDataContainer();
        String phase = data.get(markerPhaseKey, PersistentDataType.STRING);
        UUID identity;
        try {
            identity = UUID.fromString(data.get(markerIdKey, PersistentDataType.STRING));
        } catch (IllegalArgumentException | NullPointerException invalid) {
            identity = null;
        }
        if (identity == null
                || !("AUCTION_ESCROWED".equals(phase) || "AUCTION_RETAINED".equals(phase))) {
            receiptReconciliations.remove(owner);
            uncertainDeliveries.add(owner);
            plugin.getLogger().severe(
                    "Auction playerdata marker of " + owner
                            + " is unreadable; the inventory stays held.");
            return;
        }
        UUID listingId = identity;
        boolean escrowed = "AUCTION_ESCROWED".equals(phase);
        persistence.listing(listingId).whenComplete((found, failure) -> onMain(() -> {
            if (currentPlayer(player) == null) return;
            receiptReconciliations.remove(owner);
            if (failure != null || found == null || found.isEmpty()) {
                uncertainDeliveries.add(owner);
                return;
            }
            AuctionListingSnapshot listing = found.get();
            byte[] manifest = listing.itemSha256();
            if (!listing.sellerId().equals(owner)
                    || markerPhase(player, listingId, manifest).filter(phase::equals).isEmpty()) {
                uncertainDeliveries.add(owner);
                plugin.getLogger().severe(
                        "Auction marker for listing " + listingId
                                + " does not match SQLite; the inventory stays held.");
                return;
            }
            if (listing.state() != AuctionListingState.PREPARING) {
                // ESCROWED: the escrow decision is already durable. RETAINED:
                // only an aborted (CANCELLED) preparation agrees with an item
                // that stayed in the inventory; anything else is held.
                if (!escrowed && listing.state() != AuctionListingState.CANCELLED) {
                    uncertainDeliveries.add(owner);
                    plugin.getLogger().severe(
                            "Auction listing " + listingId + " is " + listing.state()
                                    + " but playerdata says its item was retained; held.");
                    return;
                }
                AuctionPublicGuiController controller = publicController;
                if (controller != null) {
                    controller.indexed(listing);
                }
                releaseSettledMarker(player, listingId, manifest, persistence);
                return;
            }
            verify(player, listingId, phase, manifest, checked -> {
                if (!checked.verified()) {
                    uncertainDeliveries.add(owner);
                    plugin.getLogger().severe(
                            "Auction listing " + listingId
                                    + " remains PREPARING because its playerdata marker is ambiguous.");
                    return;
                }
                (escrowed
                        ? persistence.activate(listingId, manifest)
                        : persistence.abortPreparation(listingId, owner, manifest))
                        .whenComplete((settled, settleFailure) -> onMain(() -> {
                            if (currentPlayer(player) == null) return;
                            if (!applied(settled, settleFailure)) {
                                uncertainDeliveries.add(owner);
                                plugin.getLogger().severe(
                                        "Auction listing " + listingId
                                                + " could not be settled from its marker ("
                                                + (settled == null ? "no result" : settled.status())
                                                + "); the inventory stays held.");
                                return;
                            }
                            AuctionPublicGuiController controller = publicController;
                            if (escrowed && controller != null) {
                                settled.listing().ifPresent(controller::indexed);
                            }
                            releaseSettledMarker(player, listingId, manifest, persistence);
                        }));
            });
        }));
    }

    private void releaseSettledMarker(
            Player player,
            UUID identity,
            byte[] manifest,
            AuctionPersistenceService persistence
    ) {
        UUID owner = player.getUniqueId();
        if (!clearMarkerIfNames(player, identity, manifest)) {
            uncertainDeliveries.add(owner);
            return;
        }
        player.saveData();
        uncertainDeliveries.remove(owner);
        barriers.remove(owner);
        recoverPlayer(player);
    }

    private void reconcileDeliveryReceipt(Player player, AuctionPersistenceService persistence) {
        UUID owner = player.getUniqueId();
        if (!receiptReconciliations.add(owner)) return;
        barriers.add(owner);
        UUID identity;
        try {
            identity = UUID.fromString(player.getPersistentDataContainer().get(markerIdKey, PersistentDataType.STRING));
        } catch (IllegalArgumentException | NullPointerException invalid) {
            receiptReconciliations.remove(owner);
            uncertainDeliveries.add(owner);
            return;
        }
        persistence.delivery(identity, owner).whenComplete((found, failure) -> onMain(() -> {
            if (currentPlayer(player) == null) return;
            receiptReconciliations.remove(owner);
            if (failure != null || found == null || found.isEmpty()) {
                uncertainDeliveries.add(owner);
                return;
            }
            AuctionDeliverySnapshot delivery = found.get();
            String phase = delivery.kind() == AuctionDeliveryKind.BUYER_PURCHASE
                    ? "AUCTION_DELIVERED" : "AUCTION_RECLAIMED";
            if (markerPhase(player, identity, delivery.itemSha256()).filter(phase::equals).isEmpty()) {
                uncertainDeliveries.add(owner);
                return;
            }
            if (delivery.state() == AuctionDeliveryState.DELIVERED) {
                if (!clearMarkerIfNames(player, identity, delivery.itemSha256())) {
                    uncertainDeliveries.add(owner);
                    return;
                }
                player.saveData();
                uncertainDeliveries.remove(owner);
                barriers.remove(owner);
                recoverPlayer(player);
            } else if (delivery.state() == AuctionDeliveryState.LEASED) {
                uncertainDeliveries.remove(owner);
                barriers.remove(owner);
                deliverClaim(player, delivery, persistence);
            } else {
                uncertainDeliveries.add(owner);
            }
        }));
    }

    private void setMarker(Player player, UUID identity, String phase, byte[] manifest) {
        PersistentDataContainer data = player.getPersistentDataContainer();
        data.set(markerIdKey, PersistentDataType.STRING, identity.toString());
        data.set(markerPhaseKey, PersistentDataType.STRING, phase);
        data.set(markerManifestKey, PersistentDataType.BYTE_ARRAY, manifest.clone());
    }

    private Optional<String> markerPhase(
            Player player,
            UUID identity,
            byte[] manifest
    ) {
        PersistentDataContainer data = player.getPersistentDataContainer();
        String id = data.get(markerIdKey, PersistentDataType.STRING);
        String phase = data.get(markerPhaseKey, PersistentDataType.STRING);
        byte[] stored = data.get(markerManifestKey, PersistentDataType.BYTE_ARRAY);
        return identity.toString().equals(id)
                && phase != null
                && stored != null
                && MessageDigest.isEqual(stored, manifest)
                ? Optional.of(phase) : Optional.empty();
    }

    /**
     * Clears the marker only while it still names {@code identity} and
     * {@code manifest}; a marker written for anything else is left for its own
     * reconciliation. Returns whether it was cleared.
     */
    private boolean clearMarkerIfNames(Player player, UUID identity, byte[] manifest) {
        if (markerPhase(player, identity, manifest).isEmpty()) {
            return false;
        }
        PersistentDataContainer data = player.getPersistentDataContainer();
        data.remove(markerIdKey);
        data.remove(markerPhaseKey);
        data.remove(markerManifestKey);
        return true;
    }

    private boolean inventoryContains(Player player, byte[] expected) {
        return Arrays.stream(player.getInventory().getStorageContents())
                .anyMatch(item -> exact(item, expected));
    }

    private boolean exact(ItemStack first, ItemStack second) {
        return first != null && second != null
                && exact(first, second.serializeAsBytes());
    }

    private boolean exact(ItemStack stack, byte[] expectedBytes) {
        if (stack == null || stack.getType().isAir()) {
            return false;
        }
        try {
            return MessageDigest.isEqual(
                    sha256(stack.serializeAsBytes()),
                    sha256(expectedBytes));
        } catch (RuntimeException exception) {
            return false;
        }
    }

    private boolean restoreIfPossible(Player player, ItemStack item) {
        if (player.getInventory().getItemInMainHand().getType().isAir()) {
            player.getInventory().setItemInMainHand(item.clone());
            return true;
        }
        int slot = player.getInventory().firstEmpty();
        if (slot >= 0) {
            player.getInventory().setItem(slot, item.clone());
            return true;
        }
        return false;
    }

    private static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable.", exception);
        }
    }

    private static byte[] recoveryProof(UUID id, byte[] manifest, String phase) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(id.toString().getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            digest.update((byte) 0);
            digest.update(manifest);
            digest.update((byte) 0);
            digest.update(phase.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            return digest.digest();
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable.", exception);
        }
    }

    private ItemStack button(
            AuctionButtonConfig configured,
            Map<String, String> placeholders
    ) {
        ItemStack item = new ItemStack(configured.material());
        ItemMeta meta = item.getItemMeta();
        meta.customName(ConfigText.item(configured.name(), placeholders));
        meta.lore(configured.lore().stream()
                .map(line -> ConfigText.item(line, placeholders))
                .toList());
        meta.getPersistentDataContainer().set(
                projectionControlKey,
                PersistentDataType.BYTE,
                (byte) 1);
        item.setItemMeta(meta);
        return item;
    }

    private String durationText() {
        return durationText(config.listingDuration(), config.browse().listingDisplay());
    }

    /** Uses the owner's configured countdown suffixes (shipped: h and s). */
    static String durationText(java.time.Duration duration, AuctionListingDisplayConfig display) {
        long seconds = duration.toSeconds();
        return seconds % 3600L == 0L
                ? (seconds / 3600L) + display.hourSuffix()
                : seconds + display.secondSuffix();
    }

    private void invalidPrice(Player player) {
        message(player, AuctionMessageKey.INVALID_PRICE, Map.of(
                "%minimum%", AuctionItemPresentation.compactMoney(config.minimumPrice()),
                "%maximum%", AuctionItemPresentation.compactMoney(config.maximumPrice())));
        sound(player, config.sounds().failure());
    }

    /**
     * A player whose effective limit already exceeds the base one has bought
     * the rank, so telling them to buy it is wrong. They get the plain
     * out-of-slots message instead.
     */
    private AuctionMessageKey limitReachedMessage(int effectiveLimit) {
        return config != null && effectiveLimit > config.maximumActiveListings()
                ? AuctionMessageKey.LIMIT_REACHED_UPGRADED
                : AuctionMessageKey.LIMIT_REACHED;
    }

    private void message(
            CommandSender sender,
            AuctionMessageKey key,
            Map<String, String> replacements
    ) {
        AuctionMessage configured = config == null
                ? new AuctionMessage(
                        "<red>The Auction House is unavailable.",
                        AuctionMessageDelivery.CHAT)
                : config.message(key);
        Component component = ConfigText.parse(configured.text(), replacements);
        if (configured.delivery() == AuctionMessageDelivery.DISABLED) {
            return;
        }
        if (configured.delivery() == AuctionMessageDelivery.ACTION_BAR
                && sender instanceof Player player) {
            player.sendActionBar(component);
        } else {
            sender.sendMessage(component);
        }
    }

    private void sound(Player player, ConfiguredSound configured) {
        if (!plugin.auctionSounds(player.getUniqueId())) {
            return;
        }
        configured.play(player);
    }

    private Player currentPlayer(Player expected) {
        Player current = plugin.getServer().getPlayer(expected.getUniqueId());
        return current == expected && current.isOnline() ? current : null;
    }

    /** True while {@code player} is still the live connection for its UUID. */
    boolean isCurrent(Player player) {
        return player != null && currentPlayer(player) != null;
    }

    /**
     * Releases a barrier on behalf of a departed connection, but only while no
     * replacement connection is online: a barrier held for the replacement
     * belongs to it. Matches onQuit, which keeps only uncertain deliveries.
     */
    private void releaseDepartedBarrier(Player departed) {
        UUID id = departed.getUniqueId();
        if (plugin.getServer().getPlayer(id) == null && !uncertainDeliveries.contains(id)) {
            barriers.remove(id);
        }
    }

    public boolean inventoryBlocked(UUID playerId) {
        return barriers.contains(playerId) || uncertainDeliveries.contains(playerId);
    }

    boolean acquireBarrier(UUID playerId) {
        requirePrimaryThread();
        if (uncertainDeliveries.contains(playerId) || plugin.hasEventInventory(playerId)
                || plugin.hasShopInventoryTransfer(playerId) || plugin.hasSellInventoryTransfer(playerId)
                || plugin.hasBankInventoryTransfer(playerId)) return false;
        Player player = plugin.getServer().getPlayer(playerId);
        if (player != null && auctionMarkerPresent(player)) {
            moneyModule.auctionPersistence().ifPresent(persistence -> reconcileMarker(player, persistence));
            return false;
        }
        return barriers.add(playerId);
    }

    void releaseBarrier(UUID playerId) {
        requirePrimaryThread();
        if (!uncertainDeliveries.contains(playerId)) barriers.remove(playerId);
    }

    /**
     * Releases the barrier {@code owner} acquired. A callback that outlived
     * its connection leaves a replacement connection's barrier alone.
     */
    void releaseBarrier(Player owner) {
        requirePrimaryThread();
        Player online = plugin.getServer().getPlayer(owner.getUniqueId());
        if (online != null && online != owner) {
            return;
        }
        releaseBarrier(owner.getUniqueId());
    }

    private void onMain(Runnable action) {
        if (!plugin.isEnabled()) {
            return;
        }
        if (Bukkit.isPrimaryThread()) {
            action.run();
        } else {
            plugin.getServer().getScheduler().runTask(plugin, action);
        }
    }

    private static void requirePrimaryThread() {
        if (!Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("Auction Bukkit work must run on the main thread.");
        }
    }

    private record Session(
            UUID sessionId,
            Player player,
            ItemStack snapshot,
            MoneyAmount price,
            Inventory inventory,
            AtomicBoolean processing
    ) {
    }
}
