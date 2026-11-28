package com.shotzok.economy.auction;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.preference.PlayerUiPreferenceStore;
import com.shotzok.core.ui.GuiSlot;
import com.shotzok.core.sound.ConfiguredSound;
import com.shotzok.core.text.ConfigText;
import com.shotzok.core.ui.EconomyUiOrigin;
import com.shotzok.core.ui.EconomyUiNavigation;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.MoneyBalanceStatus;
import com.shotzok.economy.money.MoneyService;
import com.shotzok.economy.money.MoneyServiceState;
import com.shotzok.economy.money.ShotzokMoneyModule;
import com.shotzok.economy.sell.SellPriceSnapshot;
import com.shotzok.settings.ClientSupport;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.PrepareAnvilEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.AnvilInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.view.AnvilView;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitTask;

/**
 * Phase 5B presentation adapter. The RAM index decides only what to display;
 * every action re-enters {@link AuctionPersistenceService} as authority.
 */
final class AuctionPublicGuiController implements Listener, AutoCloseable {
    private static final String QUERY_CLEAR_MARKER = "%query-clear%";
    private static final int PAGE_SIZE = 45;
    private static final int QUERY_QUEUE_CAPACITY = 128;
    /** Server-wide floor between Refresh-triggered SQLite resyncs. */
    static final long REFRESH_REBUILD_INTERVAL_MILLIS = 30_000L;

    private final ShotzokCorePlugin plugin;
    private final ShotzokMoneyModule moneyModule;
    private final ShotzokAuctionModule module;
    private final AuctionConfig config;
    private final AuctionSearchParser parser;
    private final AuctionSearchIndex index;
    private final AuctionItemPresentation presentation;
    private final AuctionSellerNameCache sellerNames;
    private final AuctionListingWorthResolver worthResolver;
    private final AuctionAdaptiveSearchInput<AuctionBrowseContext> searchInput;
    private final ThreadPoolExecutor queryExecutor;
    private final Map<UUID, GuiSession> sessions = new HashMap<>();
    private final PlayerUiPreferenceStore preferences;
    private final java.util.Set<UUID> transitioning = new java.util.HashSet<>();
    private final AtomicLong generation = new AtomicLong();
    private final AtomicBoolean rebuilding = new AtomicBoolean();
    private final Map<UUID, Runnable> rebuildWaiters = new LinkedHashMap<>();
    /** Live mutations seen while a rebuild runs; guarded by itself. */
    private final Map<UUID, Optional<AuctionIndexedListing>> rebuildJournal =
            new LinkedHashMap<>();
    private volatile boolean indexReady;
    private boolean readyAnnounced;
    /**
     * Identifies the page chain that owns the running rebuild. A chain whose
     * token is no longer current (a failure or a newer rebuild replaced it)
     * stops at its next page instead of racing the new one. Main thread only.
     */
    private long rebuildToken;
    /**
     * True while the running rebuild is only a Refresh resync of an index that
     * was already ready; a transient SQLite read failure then keeps serving
     * that index instead of taking Browse and Discord offline.
     */
    private boolean rebuildKeepsServing;
    private long lastRefreshRebuildMillis;
    private volatile boolean closing;
    private BukkitTask countdownTask;

    AuctionPublicGuiController(
            ShotzokCorePlugin plugin,
            ShotzokMoneyModule moneyModule,
            ShotzokAuctionModule module,
            AuctionConfig config,
            NamespacedKey projectionControlKey,
            ClientSupport clientSupport,
            Supplier<Optional<SellPriceSnapshot>> sellPrices
    ) {
        this.plugin = plugin;
        this.moneyModule = moneyModule;
        this.module = module;
        this.config = config;
        this.sellerNames = new AuctionSellerNameCache(plugin.getServer());
        // One plugin-owned store for data/ui-preferences.yml: Bounty writes the
        // same file, and two instances would overwrite each other's values.
        this.preferences = plugin.uiPreferences();
        this.parser = new AuctionSearchParser(
                config.search().maximumQueryLength(),
                config.search().maximumTokens(),
                config.search().aliases());
        this.index = new AuctionSearchIndex(config.search().maximumIndexedListings());
        this.presentation = new AuctionItemPresentation(
                projectionControlKey, config.browse().listingDisplay(), config.uiText());
        this.worthResolver = new AuctionListingWorthResolver(sellPrices);
        this.searchInput = new AuctionAdaptiveSearchInput<>(
                plugin,
                clientSupport,
                config.searchInput(),
                config.search().maximumQueryLength(),
                AuctionBrowseContext::query,
                result -> {
                    sound(result.player(), config.sounds().search());
                    openBrowse(result.player(), result.context().withQuery(result.query()));
                },
                (player, context) -> {
                    sound(player, config.sounds().cancel());
                    openBrowse(player, context);
                },
                this::openAnvilSearch);
        this.queryExecutor = new ThreadPoolExecutor(
                1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(QUERY_QUEUE_CAPACITY),
                runnable -> {
                    Thread thread = new Thread(runnable, "shotzok-auction-search");
                    thread.setDaemon(true);
                    return thread;
                },
                new ThreadPoolExecutor.AbortPolicy());
    }

    /** Namespace so Auction and Bounty can share one preferences file. */
    private static final String SORT_PREFERENCE = "auction-sort";

    private AuctionListingSort preferredSort(UUID playerId) {
        return preferences
                .get(SORT_PREFERENCE, playerId, AuctionListingSort.class)
                .orElseGet(() -> config.browse().defaultSort());
    }

    void enable() {
        sellerNames.load();
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getScheduler().runTaskLater(
                plugin, () -> rebuildIndex(null, null), 20L);
        long refreshTicks = config.browse().listingDisplay().countdownRefreshTicks();
        countdownTask = plugin.getServer().getScheduler().runTaskTimer(
                plugin, this::refreshVisibleCountdowns, refreshTicks, refreshTicks);
    }

    boolean command(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) {
            message(sender, AuctionMessageKey.PLAYER_ONLY, Map.of());
            return true;
        }
        if (!player.hasPermission(config.usePermission())) {
            message(player, AuctionMessageKey.NO_PERMISSION, Map.of());
            sound(player, config.sounds().failure());
            return true;
        }
        boolean fromMainMenu = args.length >= 1 && args[0].equals("__menu");
        String query = fromMainMenu
                ? String.join(" ", java.util.Arrays.copyOfRange(args, 1, args.length))
                : String.join(" ", args);
        openBrowse(player, new AuctionBrowseContext(
                query,
                preferredSort(player.getUniqueId()),
                0,
                fromMainMenu ? EconomyUiOrigin.MAIN_MENU : EconomyUiOrigin.DIRECT));
        sound(player, config.sounds().open());
        return true;
    }

    List<String> tabComplete(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)
                || !player.hasPermission(config.usePermission())) {
            return List.of();
        }
        if (args.length == 1 && player.hasPermission(config.sellPermission())
                && "sell".startsWith(args[0].toLowerCase(Locale.ROOT))) {
            return List.of("sell");
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("sell")
                && player.hasPermission(config.sellPermission())) {
            String prefix = args[1].toLowerCase(Locale.ROOT);
            return List.of("1k", "10k", "100k", "1m", "10m", "100m", "1b")
                    .stream().filter(value -> value.startsWith(prefix)).toList();
        }
        return List.of();
    }

    void cancelSearchInput(Player player) {
        searchInput.cancelPlayer(player, false);
    }

    void indexed(AuctionListingSnapshot listing) {
        if (listing == null || listing.state() != AuctionListingState.ACTIVE) {
            return;
        }
        requireMain();
        AuctionIndexedListing mapped = mapChecked(listing);
        if (mapped != null) {
            try {
                // Readiness belongs to a completed rebuild only: one upsert
                // into an empty or half-built index is not a browsable view.
                indexUpsert(mapped);
            } catch (IllegalStateException exception) {
                failIndex("Auction index capacity was exceeded.", exception);
            }
        }
    }

    void removed(UUID listingId) {
        indexRemove(listingId);
    }

    /*
     * Every live index mutation goes through these two methods. While a
     * rebuild is reading SQLite page by page, the mutation is also journalled
     * and re-applied after index.replace(...), so a listing activated or
     * removed during the rebuild is neither dropped nor resurrected. removed()
     * may be called from the storage thread, hence the lock.
     */
    private void indexUpsert(AuctionIndexedListing listing) {
        synchronized (rebuildJournal) {
            index.upsert(listing);
            if (rebuilding.get()) {
                rebuildJournal.put(listing.listingId(), Optional.of(listing));
            }
        }
    }

    private void indexRemove(UUID listingId) {
        synchronized (rebuildJournal) {
            index.remove(listingId);
            if (rebuilding.get()) {
                rebuildJournal.put(listingId, Optional.empty());
            }
        }
    }

    private void openBrowse(Player player, AuctionBrowseContext requested) {
        requireMain();
        searchInput.cancelPlayer(player, false);
        if (!available()) {
            message(player, AuctionMessageKey.STORAGE_UNAVAILABLE, Map.of());
            sound(player, config.sounds().failure());
            returnToMainMenuAfterOpenFailure(player, requested);
            return;
        }
        AuctionSearchQuery parsed;
        try {
            parsed = sellerNames.query(requested.query(), parser);
        } catch (IllegalArgumentException exception) {
            message(player, AuctionMessageKey.INVALID_SEARCH, Map.of());
            sound(player, config.sounds().failure());
            returnToMainMenuAfterOpenFailure(player, requested);
            return;
        }
        UUID sessionId = UUID.randomUUID();
        AuctionGuiHolder holder = new AuctionGuiHolder(sessionId, AuctionGuiType.BROWSE);
        Map<String, String> initialPage = Map.of("%page%", "1", "%pages%", "1");
        Inventory inventory = Bukkit.createInventory(
                holder, 54, ConfigText.parse(config.browse().title(), initialPage));
        holder.attach(inventory);
        GuiSession session = new GuiSession(
                sessionId, AuctionGuiType.BROWSE, inventory,
                requested.withQuery(parsed.source()), null, AuctionYoursFilter.ACTIVE);
        replaceSession(player, session);
        renderBrowseControls(session, 0, 1);
        player.openInventory(inventory);
        if (!indexReady) {
            message(player, AuctionMessageKey.LOADING, Map.of());
            rebuildIndex(
                    player.getUniqueId(),
                    () -> loadBrowse(player, session));
        } else {
            loadBrowse(player, session);
        }
    }

    private void loadBrowse(Player player, GuiSession session) {
        if (!current(player, session)) {
            return;
        }
        long requestGeneration = generation.incrementAndGet();
        session.generation = requestGeneration;
        AuctionSearchQuery query;
        try {
            query = sellerNames.query(session.browse.query(), parser);
        } catch (IllegalArgumentException exception) {
            message(player, AuctionMessageKey.INVALID_SEARCH, Map.of());
            return;
        }
        submitQuery(
                player,
                () -> index.query(query, session.browse.sort()),
                matches -> {
                    if (!current(player, session)
                            || session.generation != requestGeneration) {
                        return;
                    }
                    int pages = Math.max(1, (matches.size() + PAGE_SIZE - 1) / PAGE_SIZE);
                    int page = Math.min(session.browse.page(), pages - 1);
                    session.browse = session.browse.withPage(page);
                    int from = page * PAGE_SIZE;
                    int to = Math.min(matches.size(), from + PAGE_SIZE);
                    List<AuctionIndexedListing> selected =
                            from >= to ? List.of() : matches.subList(from, to);
                    List<UUID> ids = selected.stream()
                            .map(AuctionIndexedListing::listingId).toList();
                    persistence().listingsById(ids).whenComplete((rows, failure) ->
                            onMain(() -> renderBrowseRows(
                                    player, session, requestGeneration,
                                    selected, rows, failure, pages)));
                });
    }

    private void renderBrowseRows(
            Player player,
            GuiSession session,
            long requestGeneration,
            List<AuctionIndexedListing> selected,
            List<AuctionListingSnapshot> rows,
            Throwable failure,
            int pages
    ) {
        if (!current(player, session) || session.generation != requestGeneration) {
            return;
        }
        if (failure != null || rows == null) {
            message(player, AuctionMessageKey.STORAGE_UNAVAILABLE, Map.of());
            return;
        }
        Map<UUID, AuctionListingSnapshot> byId = new HashMap<>();
        for (AuctionListingSnapshot row : rows) {
            byId.put(row.listingId(), row);
        }
        Instant renderClock = Instant.now();
        Optional<SellPriceSnapshot> prices = worthResolver.snapshot();
        session.rows.clear();
        session.displayed.clear();
        session.expiryRefreshPending = false;
        for (int slot = 0; slot < PAGE_SIZE; slot++) {
            session.inventory.setItem(slot, null);
        }
        int slot = 0;
        for (AuctionIndexedListing indexed : selected) {
            AuctionListingSnapshot authoritative = byId.get(indexed.listingId());
            ItemStack item = visibleListing(authoritative, indexed.revision(), renderClock);
            // Timed Keyshop gear that ran out mid-listing leaves Browse rather
            // than being shown as a purchase nobody is allowed to complete. The
            // row stays ACTIVE in SQLite so the seller can still cancel it from
            // Yours, and either way its return claim closes empty.
            if (item == null) {
                indexRemove(indexed.listingId());
                continue;
            }
            displayListing(
                    session, slot, authoritative, item, renderClock, prices);
            session.rows.add(authoritative);
            slot++;
        }
        renderBrowseControls(session, session.browse.page(), pages);
        session.browsePages = pages;
        updateTitle(
                player,
                session,
                config.browse().title(),
                Map.of(
                        "%page%", String.valueOf(session.browse.page() + 1),
                        "%pages%", String.valueOf(pages)));
    }

    private ItemStack visibleListing(AuctionListingSnapshot row, int revision, Instant now) {
        if (row == null || row.state() != AuctionListingState.ACTIVE || row.revision() != revision
                || !row.expiresAt().isAfter(now)) return null;
        ItemStack item = deserializeChecked(row);
        return item == null || module.expiredGear().expired(item) ? null : item;
    }

    CompletableFuture<AuctionPublicPage> publicPage(String search, int requestedPage, int size) {
        requireMain();
        if (closing || !indexReady || requestedPage < 0 || size < 1 || size > 15)
            return CompletableFuture.failedFuture(new IllegalStateException("unavailable"));
        AuctionSearchQuery query;
        try { query = sellerNames.query(search, parser); }
        catch (IllegalArgumentException failure) { return CompletableFuture.failedFuture(new IllegalArgumentException("invalid-search")); }
        try {
            return CompletableFuture.supplyAsync(() -> index.query(query, AuctionListingSort.RECENTLY_LISTED), queryExecutor)
                    .thenCompose(matches -> {
                        int pages = Math.max(1, (matches.size() + size - 1) / size);
                        int page = Math.min(requestedPage, pages - 1), from = page * size;
                        List<AuctionIndexedListing> selected = matches.subList(from, Math.min(matches.size(), from + size));
                        return persistence().listingsById(selected.stream().map(AuctionIndexedListing::listingId).toList()).thenCompose(rows -> {
                            var result = new CompletableFuture<AuctionPublicPage>();
                            onMain(() -> {
                                try {
                                    Map<UUID, AuctionListingSnapshot> byId = new HashMap<>();
                                    rows.forEach(row -> byId.put(row.listingId(), row));
                                    List<Map<String, String>> entries = new ArrayList<>();
                                    Instant now = Instant.now();
                                    for (var indexed : selected) {
                                        var row = byId.get(indexed.listingId());
                                        ItemStack item = visibleListing(row, indexed.revision(), now);
                                        if (item == null) { indexRemove(indexed.listingId()); continue; }
                                        var name = item.getItemMeta().displayName();
                                        String title = name == null ? item.getType().name().toLowerCase(Locale.ROOT).replace('_', ' ')
                                                : net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(name);
                                        entries.add(Map.of("listing", Long.toString(row.sequence()), "item", title,
                                                "quantity", Integer.toString(row.quantity()), "seller", sellerName(row.sellerId()),
                                                "price", AuctionItemPresentation.compactMoney(row.price()),
                                                "seconds", Long.toString(Math.max(0, java.time.Duration.between(now, row.expiresAt()).toSeconds()))));
                                    }
                                    result.complete(new AuctionPublicPage(page, pages, entries));
                                } catch (RuntimeException failure) { result.completeExceptionally(failure); }
                            });
                            return result.orTimeout(10, TimeUnit.SECONDS);
                        });
                    });
        } catch (RejectedExecutionException failure) { return CompletableFuture.failedFuture(new IllegalStateException("unavailable")); }
    }

    private void renderBrowseControls(GuiSession session, int page, int pages) {
        AuctionBrowseConfig browse = config.browse();
        boolean queryActive = !session.browse.query().isBlank();
        Map<String, String> replacements = Map.of(
                "%page%", String.valueOf(page + 1),
                "%pages%", String.valueOf(pages),
                "%query%", queryActive
                        ? session.browse.query() : browse.searchNone());
        Map<String, Component> filterMarks = Map.of(
                "%lowest%", ConfigText.parse(mark(
                        session.browse.sort() == AuctionListingSort.LOWEST_PRICE)),
                "%highest%", ConfigText.parse(mark(
                        session.browse.sort() == AuctionListingSort.HIGHEST_PRICE)),
                "%recent%", ConfigText.parse(mark(
                        session.browse.sort() == AuctionListingSort.RECENTLY_LISTED)));
        for (int slot = 45; slot < 54; slot++) {
            session.inventory.setItem(
                    slot,
                    browse.fillerEnabled() ? button(browse.filler(), replacements) : null);
        }
        // A control whose slot is GuiSlot.DISABLED is not rendered at all.
        setControl(session, browse.searchSlot(),
                () -> searchButton(browse.search(), replacements, queryActive));
        setControl(session, browse.filterSlot(),
                () -> button(browse.filter(), replacements, filterMarks));
        setControl(session, browse.previousSlot(),
                () -> button(browse.previous(), replacements));
        setControl(session, browse.refreshSlot(),
                () -> button(browse.refresh(), replacements));
        setControl(session, browse.nextSlot(),
                () -> button(browse.next(), replacements));
        setControl(session, browse.yoursSlot(),
                () -> button(browse.yours(), replacements));
        setControl(session, browse.sellSlot(),
                () -> button(browse.sell(), replacements));
    }

    /** Renders a control unless its slot is GuiSlot.DISABLED. */
    private void setControl(
            GuiSession session,
            int slot,
            java.util.function.Supplier<ItemStack> item) {
        if (GuiSlot.enabled(slot)) {
            session.inventory.setItem(slot, item.get());
        }
    }

    /**
     * True only for an enabled control. Without the disabled check a clicked
     * slot could match a hidden button and fire it.
     */
    private static boolean matches(int clickedSlot, int controlSlot) {
        return GuiSlot.enabled(controlSlot) && clickedSlot == controlSlot;
    }

    private void displayListing(
            GuiSession session,
            int slot,
            AuctionListingSnapshot listing,
            ItemStack source,
            Instant renderClock,
            Optional<SellPriceSnapshot> prices
    ) {
        DisplayedListing displayed = new DisplayedListing(
                slot, listing, source.clone());
        session.displayed.add(displayed);
        renderDisplayed(session, displayed, renderClock, prices);
    }

    private void renderDisplayed(
            GuiSession session,
            DisplayedListing displayed,
            Instant renderClock,
            Optional<SellPriceSnapshot> prices
    ) {
        AuctionItemPresentation.ListingDisplay values =
                new AuctionItemPresentation.ListingDisplay(
                        displayed.listing.price(),
                        sellerName(displayed.listing.sellerId()),
                        AuctionTimeLeftFormatter.format(
                                displayed.listing.expiresAt(),
                                renderClock,
                                config.browse().listingDisplay()),
                        worthResolver.resolve(prices, displayed.source));
        if (!displayed.renderState.update(values)) {
            return;
        }
        session.inventory.setItem(
                displayed.slot,
                presentation.listing(displayed.source, values));
    }

    private void refreshVisibleCountdowns() {
        requireMain();
        if (closing || sessions.isEmpty()) {
            return;
        }
        Instant renderClock = Instant.now();
        Optional<SellPriceSnapshot> prices = worthResolver.snapshot();
        for (Map.Entry<UUID, GuiSession> entry :
                List.copyOf(sessions.entrySet())) {
            Player player = Bukkit.getPlayer(entry.getKey());
            GuiSession session = entry.getValue();
            if (player == null || !current(player, session)) {
                continue;
            }
            if (session.type == AuctionGuiType.BROWSE
                    && session.displayed.stream().anyMatch(displayed ->
                    !displayed.listing.expiresAt().isAfter(renderClock))) {
                for (DisplayedListing displayed : session.displayed) {
                    if (!displayed.listing.expiresAt().isAfter(renderClock)) {
                        indexRemove(displayed.listing.listingId());
                    }
                }
                if (!session.expiryRefreshPending) {
                    session.expiryRefreshPending = true;
                    loadBrowse(player, session);
                }
                continue;
            }
            for (DisplayedListing displayed : session.displayed) {
                renderDisplayed(session, displayed, renderClock, prices);
            }
        }
    }

    private void openAnvilSearch(Player player, AuctionBrowseContext context) {
        UUID sessionId = UUID.randomUUID();
        AuctionGuiHolder holder = new AuctionGuiHolder(sessionId, AuctionGuiType.SEARCH);
        Inventory inventory = Bukkit.createInventory(
                holder, org.bukkit.event.inventory.InventoryType.ANVIL,
                ConfigText.parse(config.search().title()));
        holder.attach(inventory);
        GuiSession search = new GuiSession(
                sessionId, AuctionGuiType.SEARCH, inventory,
                context, context, AuctionYoursFilter.ACTIVE);
        // The configured search.input-item name is the empty-query prompt; an
        // active query replaces it so the anvil opens pre-filled for editing.
        ItemStack input = button(config.search().input(), Map.of());
        if (!context.query().isBlank()) {
            ItemMeta meta = input.getItemMeta();
            meta.customName(Component.text(context.query()));
            input.setItemMeta(meta);
        }
        inventory.setItem(0, input);
        replaceSession(player, search);
        player.openInventory(inventory);
    }

    @EventHandler
    public void onPrepareAnvil(PrepareAnvilEvent event) {
        if (!(event.getView().getPlayer() instanceof Player player)) {
            return;
        }
        GuiSession session = sessions.get(player.getUniqueId());
        if (session == null || session.type != AuctionGuiType.SEARCH
                || event.getView().getTopInventory() != session.inventory) {
            return;
        }
        ItemStack source = session.inventory.getItem(0);
        if (source != null) {
            event.setResult(presentation.suppressed(source));
            event.getView().setRepairCost(0);
        }
    }

    private void openPurchase(Player player, GuiSession browse, AuctionListingSnapshot clicked) {
        if (!player.hasPermission(config.buyPermission())) {
            message(player, AuctionMessageKey.NO_PERMISSION, Map.of());
            sound(player, config.sounds().failure());
            return;
        }
        persistence().listing(clicked.listingId()).whenComplete((found, failure) ->
                onMain(() -> {
                    if (!current(player, browse) || failure != null || found == null
                            || found.isEmpty()) {
                        message(player, AuctionMessageKey.LISTING_UNAVAILABLE, Map.of());
                        return;
                    }
                    AuctionListingSnapshot listing = found.orElseThrow();
                    if (listing.state() != AuctionListingState.ACTIVE
                            || listing.revision() != clicked.revision()
                            || !listing.expiresAt().isAfter(Instant.now())) {
                        indexRemove(listing.listingId());
                        message(player, AuctionMessageKey.LISTING_UNAVAILABLE, Map.of());
                        return;
                    }
                    if (listing.sellerId().equals(player.getUniqueId())) {
                        message(player, AuctionMessageKey.OWN_LISTING, Map.of());
                        return;
                    }
                    ItemStack item = deserializeChecked(listing);
                    if (item == null) {
                        message(player, AuctionMessageKey.LISTING_UNAVAILABLE, Map.of());
                        return;
                    }
                    // Refused here, before the confirmation screen and long
                    // before any Money is posted.
                    if (module.expiredGear().expired(item)) {
                        indexRemove(listing.listingId());
                        message(player, AuctionMessageKey.LISTING_UNAVAILABLE, Map.of());
                        return;
                    }
                    if (AuctionInventoryPlan.create(player.getInventory(), item) == null) {
                        message(player, AuctionMessageKey.FULL_INVENTORY, Map.of());
                        return;
                    }
                    if (!plugin.auctionPurchaseConfirmation(player.getUniqueId())) {
                        sound(player, config.sounds().confirm());
                        startPurchase(player, browse, listing);
                        return;
                    }
                    MoneyService money = moneyModule.service().orElse(null);
                    if (money == null) {
                        message(player, AuctionMessageKey.STORAGE_UNAVAILABLE, Map.of());
                        return;
                    }
                    money.balance(player.getUniqueId()).whenComplete((balance, balanceFailure) ->
                            onMain(() -> {
                                if (!current(player, browse) || balanceFailure != null
                                        || balance == null
                                        || balance.status() != MoneyBalanceStatus.AVAILABLE) {
                                    message(player, AuctionMessageKey.STORAGE_UNAVAILABLE, Map.of());
                                    return;
                                }
                                showPurchase(
                                        player, browse, listing, item,
                                        balance.balance().orElseThrow());
                            }));
                }));
    }

    private void showPurchase(
            Player player,
            GuiSession browse,
            AuctionListingSnapshot listing,
            ItemStack item,
            MoneyAmount balance
    ) {
        UUID sessionId = UUID.randomUUID();
        AuctionGuiHolder holder =
                new AuctionGuiHolder(sessionId, AuctionGuiType.PURCHASE_CONFIRM);
        Inventory inventory = Bukkit.createInventory(
                holder, 27, ConfigText.parse(config.purchase().title()));
        holder.attach(inventory);
        GuiSession confirmation = new GuiSession(
                sessionId, AuctionGuiType.PURCHASE_CONFIRM, inventory,
                browse.browse, browse.browse, AuctionYoursFilter.ACTIVE);
        confirmation.rows.add(listing);
        Instant renderClock = Instant.now();
        Optional<SellPriceSnapshot> prices = worthResolver.snapshot();
        Map<String, String> values = Map.of(
                "%price%", AuctionItemPresentation.compactMoney(listing.price()),
                "%seller%", sellerName(listing.sellerId()),
                "%balance%", AuctionItemPresentation.compactMoney(balance));
        displayListing(
                confirmation,
                config.purchase().previewSlot(),
                listing,
                item,
                renderClock,
                prices);
        inventory.setItem(
                config.purchase().infoSlot(), button(config.purchase().info(), values));
        inventory.setItem(
                config.purchase().confirmSlot(), button(config.purchase().confirm(), values));
        inventory.setItem(
                config.purchase().cancelSlot(), button(config.purchase().cancel(), values));
        replaceSession(player, confirmation);
        player.openInventory(inventory);
    }

    private void confirmPurchase(Player player, GuiSession session) {
        if (session.rows.isEmpty()) {
            return;
        }
        startPurchase(player, session, session.rows.getFirst());
    }

    private void startPurchase(
            Player player,
            GuiSession session,
            AuctionListingSnapshot expected
    ) {
        if (session.processing.getAndSet(true)) {
            return;
        }
        if (!module.acquireBarrier(player.getUniqueId())) {
            // Another transfer or an unreconciled marker owns the inventory.
            // Leaving processing set would kill this confirm screen (and Browse
            // quick-buy) for good and keep reloadSafe false.
            session.processing.set(false);
            message(player, AuctionMessageKey.STORAGE_UNAVAILABLE, Map.of());
            sound(player, config.sounds().failure());
            return;
        }
        UUID operationId = UUID.randomUUID();
        AuctionPurchaseRequest request = new AuctionPurchaseRequest(
                operationId, expected.listingId(), expected.revision(), player.getUniqueId());
        AuctionBrowseContext returnBrowse = session.browse;
        closeForTransition(player, session);
        message(player, AuctionMessageKey.PURCHASE_PREPARING, Map.of());
        persistence().listing(expected.listingId()).whenComplete((found, failure) ->
                onMain(() -> {
                    if (!module.isCurrent(player) || failure != null || found == null
                            || found.isEmpty()) {
                        module.releaseBarrier(player);
                        message(player, AuctionMessageKey.LISTING_UNAVAILABLE, Map.of());
                        reopenBrowseAfterPurchase(player, returnBrowse);
                        return;
                    }
                    AuctionListingSnapshot listing = found.orElseThrow();
                    ItemStack item = deserializeChecked(listing);
                    // The authoritative re-read immediately before settlement.
                    // Expiry is checked here too, not only when the
                    // confirmation opened, so gear that ran out while the
                    // player sat on the confirm screen still costs nothing.
                    if (listing.state() != AuctionListingState.ACTIVE
                            || listing.revision() != expected.revision()
                            || !listing.expiresAt().isAfter(Instant.now())
                            || item == null
                            || module.expiredGear().expired(item)) {
                        module.releaseBarrier(player);
                        indexRemove(listing.listingId());
                        message(player, AuctionMessageKey.LISTING_UNAVAILABLE, Map.of());
                        reopenBrowseAfterPurchase(player, returnBrowse);
                        return;
                    }
                    if (AuctionInventoryPlan.create(player.getInventory(), item) == null) {
                        module.releaseBarrier(player);
                        message(player, AuctionMessageKey.FULL_INVENTORY, Map.of());
                        reopenBrowseAfterPurchase(player, returnBrowse);
                        return;
                    }
                    submitPurchase(player, request, listing.price(), 0, returnBrowse);
                }));
    }

    private void submitPurchase(
            Player player,
            AuctionPurchaseRequest request,
            MoneyAmount price,
            int retry,
            AuctionBrowseContext returnBrowse
    ) {
        plugin.prepareCashCheckout(new com.shotzok.economy.bank.CashCheckout(request.operationId(), request.buyerId(),
                com.shotzok.economy.bank.CashCheckout.Kind.AUCTION, price.cents(), "", 0, request.listingId(), request.expectedRevision()))
                .thenCompose(funded -> funded ? persistence().purchase(request)
                        : java.util.concurrent.CompletableFuture.<AuctionStorageResult>failedFuture(new IllegalStateException("Cash unavailable")))
                .whenComplete((result, failure) -> onMain(() -> {
            if (failure != null || result == null) {
                module.releaseBarrier(player);
                message(player, AuctionMessageKey.STORAGE_UNAVAILABLE, Map.of());
                reopenBrowseAfterPurchase(player, returnBrowse);
                return;
            }
            if (result.status() == AuctionStorageStatus.COMMIT_OUTCOME_UNKNOWN && retry < 1) {
                plugin.getServer().getScheduler().runTaskLater(
                        plugin,
                        () -> submitPurchase(
                                player, request, price, retry + 1, returnBrowse),
                        20L);
                return;
            }
            switch (result.status()) {
                case APPLIED, ALREADY_APPLIED -> {
                    indexRemove(request.listingId());
                    module.releaseBarrier(player);
                    UUID sellerId = result.listing()
                            .map(AuctionListingSnapshot::sellerId)
                            .orElse(null);
                    plugin.refreshMoneyPresentation(player.getUniqueId(), sellerId);
                    result.listing().ifPresent(listing -> {
                        Player seller = Bukkit.getPlayer(listing.sellerId());
                        if (seller != null && seller.isOnline()) {
                            module.deliverSellerNotifications(seller, persistence());
                        }
                    });
                    AuctionDeliverySnapshot delivery = result.delivery().orElse(null);
                    // A stale Player (disconnected, perhaps already replaced by
                    // a new login) must not start a delivery: the claim stays
                    // PENDING in SQLite and login recovery hands it over.
                    if (module.isCurrent(player)) {
                        Runnable afterDelivery = () -> {
                            if (!module.isCurrent(player) || closing) {
                                return;
                            }
                            message(player, AuctionMessageKey.PURCHASED, Map.of(
                                    "%price%", AuctionItemPresentation.compactMoney(price)));
                            sound(player, config.sounds().purchase());
                            reopenBrowseAfterPurchase(player, returnBrowse);
                        };
                        if (delivery != null) {
                            // Silent: the purchase message and sound below are
                            // this flow's feedback, not the claim ones.
                            module.deliverPurchase(
                                    player, delivery, persistence(), afterDelivery);
                        } else {
                            deliverReplayedPurchase(player, request, afterDelivery);
                        }
                    }
                }
                case INSUFFICIENT_FUNDS -> {
                    module.releaseBarrier(player);
                    message(player, AuctionMessageKey.INSUFFICIENT_FUNDS, Map.of(
                            "%price%", AuctionItemPresentation.compactMoney(price)));
                    sound(player, config.sounds().failure());
                    reopenBrowseAfterPurchase(player, returnBrowse);
                }
                case SELF_PURCHASE -> {
                    module.releaseBarrier(player);
                    message(player, AuctionMessageKey.OWN_LISTING, Map.of());
                    sound(player, config.sounds().failure());
                    reopenBrowseAfterPurchase(player, returnBrowse);
                }
                case COMMIT_OUTCOME_UNKNOWN -> {
                    module.releaseBarrier(player);
                    message(player, AuctionMessageKey.PURCHASE_UNCERTAIN, Map.of());
                    sound(player, config.sounds().failure());
                    rebuildIndex(null, null);
                    module.recoverClaims(player, persistence());
                }
                case NOT_FOUND, ILLEGAL_STATE, STALE_VERSION -> {
                    module.releaseBarrier(player);
                    indexRemove(request.listingId());
                    message(player, AuctionMessageKey.LISTING_UNAVAILABLE, Map.of());
                    sound(player, config.sounds().failure());
                    reopenBrowseAfterPurchase(player, returnBrowse);
                }
                default -> {
                    module.releaseBarrier(player);
                    message(player, AuctionMessageKey.STORAGE_UNAVAILABLE, Map.of());
                    sound(player, config.sounds().failure());
                    reopenBrowseAfterPurchase(player, returnBrowse);
                }
            }
        }));
    }

    /**
     * A cash-funded checkout settles the purchase inside the Bank's cash
     * transaction, so the purchase call that follows is a replay: it answers
     * ALREADY_APPLIED without the delivery row. That delivery is looked up by
     * its listing and handed over with purchase feedback only; falling back to
     * generic claim recovery played the claim cue on top of the purchase one.
     * If it cannot be found it simply stays claimable.
     */
    private void deliverReplayedPurchase(
            Player player,
            AuctionPurchaseRequest request,
            Runnable afterDelivery
    ) {
        persistence().claims(player.getUniqueId(), 100).whenComplete((claims, failure) ->
                onMain(() -> {
                    AuctionDeliverySnapshot purchased = failure != null || claims == null
                            ? null
                            : purchasedDelivery(claims, request);
                    if (purchased != null && module.isCurrent(player)) {
                        module.deliverPurchase(
                                player, purchased, persistence(), afterDelivery);
                    } else {
                        afterDelivery.run();
                    }
                }));
    }

    /** The buyer's delivery row created by {@code request}'s settlement, if listed. */
    static AuctionDeliverySnapshot purchasedDelivery(
            List<AuctionDeliverySnapshot> claims,
            AuctionPurchaseRequest request
    ) {
        for (AuctionDeliverySnapshot claim : claims) {
            if (claim.kind() == AuctionDeliveryKind.BUYER_PURCHASE
                    && claim.listingId().equals(request.listingId())
                    && claim.ownerId().equals(request.buyerId())) {
                return claim;
            }
        }
        return null;
    }

    private void reopenBrowseAfterPurchase(
            Player player,
            AuctionBrowseContext returnBrowse
    ) {
        if (returnBrowse != null && !closing && module.isCurrent(player)) {
            openBrowse(player, returnBrowse);
        }
    }

    private void openYours(
            Player player,
            AuctionBrowseContext back,
            AuctionYoursFilter filter,
            int page
    ) {
        UUID sessionId = UUID.randomUUID();
        AuctionGuiHolder holder = new AuctionGuiHolder(sessionId, AuctionGuiType.YOURS);
        Map<String, String> initialPage = Map.of("%page%", "1", "%pages%", "1");
        Inventory inventory = Bukkit.createInventory(
                holder, 54, ConfigText.parse(config.yours().title(), initialPage));
        holder.attach(inventory);
        GuiSession session = new GuiSession(
                sessionId, AuctionGuiType.YOURS, inventory, back, back, filter);
        session.yoursPage = Math.max(0, page);
        replaceSession(player, session);
        player.openInventory(inventory);
        renderYours(player, session);
        loadYours(player, session);
    }

    private void loadYours(Player player, GuiSession session) {
        if (!current(player, session)) {
            return;
        }
        long requestGeneration = generation.incrementAndGet();
        session.generation = requestGeneration;
        AuctionYoursFilter requestedFilter = session.yoursFilter;
        CompletableFuture<?> future = switch (requestedFilter) {
            case ACTIVE -> persistence().listings(
                    player.getUniqueId(), AuctionListingState.ACTIVE, 0L, 100);
            case HISTORY -> persistence().listings(
                    player.getUniqueId(), AuctionListingState.SOLD, 0L, 100);
            case CLAIMABLE -> persistence().claims(player.getUniqueId(), 100);
        };
        future.whenComplete((value, failure) -> onMain(() -> {
            if (!current(player, session)
                    || session.generation != requestGeneration
                    || session.yoursFilter != requestedFilter) {
                return;
            }
            if (failure != null || value == null) {
                message(player, AuctionMessageKey.STORAGE_UNAVAILABLE, Map.of());
                return;
            }
            session.rows.clear();
            session.claims.clear();
            if (value instanceof List<?> list) {
                for (Object row : list) {
                    if (row instanceof AuctionListingSnapshot listing) {
                        session.rows.add(listing);
                    } else if (row instanceof AuctionDeliverySnapshot claim) {
                        session.claims.add(claim);
                    }
                }
            }
            renderYours(player, session);
        }));
    }

    private void renderYours(Player player, GuiSession session) {
        Instant renderClock = Instant.now();
        Optional<SellPriceSnapshot> prices = worthResolver.snapshot();
        int count = session.yoursFilter == AuctionYoursFilter.CLAIMABLE
                ? session.claims.size() : session.rows.size();
        int pages = Math.max(1, (count + PAGE_SIZE - 1) / PAGE_SIZE);
        session.yoursPage = Math.min(session.yoursPage, pages - 1);
        session.yoursPages = pages;
        for (int slot = 0; slot < PAGE_SIZE; slot++) {
            session.inventory.setItem(slot, null);
        }
        session.displayed.clear();
        session.expiryRefreshPending = false;
        int from = session.yoursPage * PAGE_SIZE;
        int to = Math.min(count, from + PAGE_SIZE);
        for (int indexInList = from; indexInList < to; indexInList++) {
            ItemStack item;
            MoneyAmount price;
            if (session.yoursFilter == AuctionYoursFilter.CLAIMABLE) {
                AuctionDeliverySnapshot claim = session.claims.get(indexInList);
                item = deserializeChecked(claim);
                price = null;
            } else {
                AuctionListingSnapshot listing = session.rows.get(indexInList);
                item = deserializeChecked(listing);
                price = listing.price();
            }
            if (item != null) {
                int slot = indexInList - from;
                if (price == null) {
                    session.inventory.setItem(
                            slot,
                            presentation.claim(
                                    item, session.claims.get(indexInList).kind()));
                } else {
                    displayListing(
                            session,
                            slot,
                            session.rows.get(indexInList),
                            item,
                            renderClock,
                            prices);
                }
            }
        }
        AuctionYoursConfig yours = config.yours();
        Map<String, String> values = Map.of(
                "%page%", String.valueOf(session.yoursPage + 1),
                "%pages%", String.valueOf(pages));
        Map<String, Component> filterMarks = Map.of(
                "%active%", ConfigText.parse(mark(
                        session.yoursFilter == AuctionYoursFilter.ACTIVE)),
                "%history%", ConfigText.parse(mark(
                        session.yoursFilter == AuctionYoursFilter.HISTORY)),
                "%claimable%", ConfigText.parse(mark(
                        session.yoursFilter == AuctionYoursFilter.CLAIMABLE)));
        for (int slot = 45; slot < 54; slot++) {
            session.inventory.setItem(
                    slot,
                    config.browse().fillerEnabled() && yours.fillerEnabled()
                            ? button(yours.filler(), values) : null);
        }
        session.inventory.setItem(
                yours.filterSlot(), button(yours.filter(), values, filterMarks));
        session.inventory.setItem(yours.refreshSlot(), button(yours.refresh(), values));
        session.inventory.setItem(
                yours.previousSlot(),
                button(yours.previous(), values));
        session.inventory.setItem(
                yours.nextSlot(),
                button(yours.next(), values));
        updateTitle(player, session, yours.title(), values);
    }

    private void cancelListing(
            Player player,
            GuiSession session,
            AuctionListingSnapshot listing
    ) {
        if (session.processing.getAndSet(true) || session.rows.isEmpty()) {
            return;
        }
        persistence().cancel(
                listing.listingId(), listing.revision(), player.getUniqueId())
                .whenComplete((result, failure) -> onMain(() -> {
                    session.processing.set(false);
                    boolean cancelled = failure == null && result != null
                            && (result.status() == AuctionStorageStatus.APPLIED
                            || result.status() == AuctionStorageStatus.ALREADY_APPLIED);
                    if (cancelled) {
                        indexRemove(listing.listingId());
                    }
                    if (!module.isCurrent(player)) {
                        // The seller left before the cancel committed. The
                        // return claim is durable; login recovery delivers it.
                        // Delivering to this stale Player would re-acquire a
                        // barrier nothing releases and freeze the next login.
                        return;
                    }
                    if (cancelled) {
                        message(player, AuctionMessageKey.CANCELLED, Map.of());
                        AuctionDeliverySnapshot delivery = result.delivery().orElse(null);
                        ItemStack item = delivery == null ? null : deserializeChecked(delivery);
                        if (delivery == null || item == null) {
                            module.recoverClaims(player, persistence());
                        } else if (AuctionInventoryPlan.create(
                                player.getInventory(), item) == null) {
                            message(player, AuctionMessageKey.FULL_INVENTORY, Map.of());
                        } else {
                            module.deliverClaim(player, delivery, persistence());
                        }
                    } else {
                        message(player, AuctionMessageKey.LISTING_UNAVAILABLE, Map.of());
                    }
                    if (current(player, session)) {
                        loadYours(player, session);
                    }
                }));
    }

    private void claim(Player player, GuiSession session, int slot) {
        int indexInList = session.yoursPage * PAGE_SIZE + slot;
        if (indexInList < 0 || indexInList >= session.claims.size()) {
            return;
        }
        AuctionDeliverySnapshot claim = session.claims.get(indexInList);
        ItemStack item = deserializeChecked(claim);
        if (item == null) {
            message(player, AuctionMessageKey.STORAGE_UNAVAILABLE, Map.of());
            return;
        }
        if (AuctionInventoryPlan.create(player.getInventory(), item) == null) {
            message(player, AuctionMessageKey.FULL_INVENTORY, Map.of());
            return;
        }
        if (session.processing.getAndSet(true)) {
            return;
        }
        module.deliverClaim(player, claim, persistence(), () -> {
            session.processing.set(false);
            if (current(player, session)) {
                loadYours(player, session);
            }
        });
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)
                || !(event.getView().getTopInventory().getHolder() instanceof AuctionGuiHolder holder)) {
            return;
        }
        GuiSession session = sessions.get(player.getUniqueId());
        if (session == null || !session.id.equals(holder.sessionId())
                || session.inventory != event.getView().getTopInventory()) {
            event.setCancelled(true);
            return;
        }
        event.setCancelled(true);
        if (session.type == AuctionGuiType.SEARCH) {
            if (event.getRawSlot() == 2 && event.getView() instanceof AnvilView anvil) {
                String text = Optional.ofNullable(anvil.getRenameText()).orElse("");
                sound(player, config.sounds().search());
                openBrowse(player, session.back.withQuery(text));
            }
            return;
        }
        if (event.getClickedInventory() != session.inventory) {
            return;
        }
        int slot = event.getSlot();
        switch (session.type) {
            case BROWSE -> browseClick(player, session, slot, event.isLeftClick(),
                    event.isRightClick());
            case PURCHASE_CONFIRM -> {
                if (slot == config.purchase().confirmSlot()) {
                    sound(player, config.sounds().confirm());
                    confirmPurchase(player, session);
                } else if (slot == config.purchase().cancelSlot()) {
                    sound(player, config.sounds().cancel());
                    openBrowse(player, session.back);
                }
            }
            case YOURS -> yoursClick(player, session, slot);
            case SHULKER_PREVIEW -> {
                if (slot == config.shulkerPreview().backSlot()) {
                    sound(player, config.sounds().back());
                    openBrowse(player, session.back);
                }
            }
            case SEARCH -> {
            }
        }
    }

    private void browseClick(
            Player player,
            GuiSession session,
            int slot,
            boolean leftClick,
            boolean rightClick
    ) {
        AuctionBrowseConfig browse = config.browse();
        if (slot >= 0 && slot < session.rows.size()) {
            AuctionListingSnapshot listing = session.rows.get(slot);
            if (rightClick) {
                sound(player, config.sounds().select());
                openShulkerPreview(player, session, listing);
            } else if (leftClick) {
                sound(player, config.sounds().select());
                openPurchase(player, session, listing);
            }
        } else if (matches(slot, browse.searchSlot())) {
            if (rightClick && !session.browse.query().isBlank()) {
                sound(player, config.sounds().search());
                openBrowse(player, session.browse.withQuery(""));
            } else if (leftClick) {
                sound(player, config.sounds().search());
                closeForTransition(player, session);
                searchInput.open(player, session.browse);
            }
        } else if (matches(slot, browse.filterSlot())) {
            sound(player, config.sounds().filter());
            AuctionListingSort selected = nextSort(session.browse.sort());
            preferences.set(SORT_PREFERENCE, player.getUniqueId(), selected);
            session.browse = session.browse.withSort(selected);
            loadBrowse(player, session);
        } else if (matches(slot, browse.previousSlot())) {
            switch (browsePreviousDestination(session.browse)) {
                case PREVIOUS_PAGE -> {
                    sound(player, config.sounds().pagePrevious());
                    session.browse = session.browse.withPage(
                            session.browse.page() - 1);
                    loadBrowse(player, session);
                }
                case MAIN_MENU -> {
                    sound(player, config.sounds().back());
                    closeForTransition(player, session);
                    plugin.openMainMenu(player);
                }
                case NONE -> {
                }
            }
        } else if (matches(slot, browse.nextSlot())
                && session.browse.page() + 1 < session.browsePages) {
            sound(player, config.sounds().pageNext());
            session.browse = session.browse.withPage(session.browse.page() + 1);
            loadBrowse(player, session);
        } else if (matches(slot, browse.refreshSlot())) {
            sound(player, config.sounds().refresh());
            // Re-renders from the RAM index, which every authoritative change
            // already updates, and re-reads the shown rows from SQLite. A
            // player-triggered full SQLite scan per click was unbounded.
            // A background resync from SQLite runs at most once per
            // REFRESH_REBUILD_INTERVAL_MILLIS server-wide and keeps serving
            // the current index while it reads.
            if (indexReady) {
                long now = System.currentTimeMillis();
                if (now - lastRefreshRebuildMillis >= REFRESH_REBUILD_INTERVAL_MILLIS) {
                    lastRefreshRebuildMillis = now;
                    rebuildIndex(null, null, true);
                }
                loadBrowse(player, session);
            } else {
                openBrowse(player, session.browse);
            }
        } else if (matches(slot, browse.yoursSlot())) {
            sound(player, config.sounds().navigate());
            openYours(player, session.browse, AuctionYoursFilter.ACTIVE, 0);
        } else if (matches(slot, browse.sellSlot())) {
            sound(player, config.sounds().navigate());
            closeForTransition(player, session);
            plugin.openSellFromAuction(
                    player,
                    () -> openBrowse(player, session.browse));
        }
    }

    private void openShulkerPreview(
            Player player,
            GuiSession browseSession,
            AuctionListingSnapshot listing
    ) {
        ItemStack source = deserializeChecked(listing);
        if (source == null) {
            message(player, AuctionMessageKey.STORAGE_UNAVAILABLE, Map.of());
            return;
        }
        Optional<List<ItemStack>> preview;
        try {
            preview = AuctionShulkerContents.read(source);
        } catch (RuntimeException exception) {
            plugin.getLogger().log(
                    Level.WARNING, "Could not render an auction shulker preview.", exception);
            message(player, AuctionMessageKey.STORAGE_UNAVAILABLE, Map.of());
            return;
        }
        if (preview.isEmpty()) {
            return;
        }
        AuctionShulkerPreviewConfig previewConfig = config.shulkerPreview();
        UUID sessionId = UUID.randomUUID();
        AuctionGuiHolder holder = new AuctionGuiHolder(
                sessionId, AuctionGuiType.SHULKER_PREVIEW);
        Inventory inventory = Bukkit.createInventory(
                holder, 36, ConfigText.parse(previewConfig.title()));
        holder.attach(inventory);
        List<ItemStack> contents = preview.orElseThrow();
        for (int slot = 0; slot < contents.size(); slot++) {
            inventory.setItem(slot, contents.get(slot));
        }
        for (int slot = 27; slot < 36; slot++) {
            inventory.setItem(
                    slot,
                    previewConfig.fillerEnabled()
                            ? button(previewConfig.filler(), Map.of()) : null);
        }
        inventory.setItem(
                previewConfig.backSlot(), button(previewConfig.back(), Map.of()));
        GuiSession previewSession = new GuiSession(
                sessionId,
                AuctionGuiType.SHULKER_PREVIEW,
                inventory,
                browseSession.browse,
                browseSession.browse,
                AuctionYoursFilter.ACTIVE);
        replaceSession(player, previewSession);
        player.openInventory(inventory);
    }

    private void yoursClick(Player player, GuiSession session, int slot) {
        AuctionYoursConfig yours = config.yours();
        if (slot >= 0 && slot < PAGE_SIZE) {
            int indexInList = session.yoursPage * PAGE_SIZE + slot;
            if (session.yoursFilter == AuctionYoursFilter.ACTIVE
                    && indexInList < session.rows.size()) {
                sound(player, config.sounds().cancel());
                cancelListing(player, session, session.rows.get(indexInList));
            } else if (session.yoursFilter == AuctionYoursFilter.CLAIMABLE) {
                sound(player, config.sounds().confirm());
                claim(player, session, slot);
            }
        } else if (slot == yours.filterSlot()) {
            sound(player, config.sounds().filter());
            session.yoursFilter = session.yoursFilter.next();
            session.yoursPage = 0;
            session.rows.clear();
            session.claims.clear();
            renderYours(player, session);
            loadYours(player, session);
        } else if (slot == yours.refreshSlot()) {
            sound(player, config.sounds().refresh());
            loadYours(player, session);
        } else if (slot == yours.previousSlot()) {
            if (session.yoursPage > 0) {
                sound(player, config.sounds().pagePrevious());
                session.yoursPage--;
                renderYours(player, session);
            } else {
                sound(player, config.sounds().back());
                openBrowse(player, session.back);
            }
        } else if (slot == yours.nextSlot()
                && session.yoursPage + 1 < session.yoursPages) {
            sound(player, config.sounds().pageNext());
            session.yoursPage++;
            renderYours(player, session);
        }
    }

    static BrowsePreviousDestination browsePreviousDestination(
            AuctionBrowseContext context
    ) {
        if (context.page() > 0) {
            return BrowsePreviousDestination.PREVIOUS_PAGE;
        }
        return context.origin() == EconomyUiOrigin.MAIN_MENU
                ? BrowsePreviousDestination.MAIN_MENU
                : BrowsePreviousDestination.NONE;
    }

    enum BrowsePreviousDestination {
        PREVIOUS_PAGE,
        MAIN_MENU,
        NONE
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof AuctionGuiHolder) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player player)
                || !(event.getInventory().getHolder() instanceof AuctionGuiHolder)) {
            return;
        }
        if (transitioning.remove(player.getUniqueId())) {
            return;
        }
        GuiSession session = sessions.get(player.getUniqueId());
        if (session != null && session.inventory == event.getInventory()) {
            sessions.remove(player.getUniqueId(), session);
            if (session.type == AuctionGuiType.SEARCH
                    && event.getReason() == InventoryCloseEvent.Reason.PLAYER
                    && player.isOnline()) {
                plugin.getServer().getScheduler().runTask(
                        plugin, () -> openBrowse(player, session.back));
            } else if (session.type != AuctionGuiType.SEARCH
                    && session.browse.origin() == EconomyUiOrigin.MAIN_MENU
                    && event.getReason() == InventoryCloseEvent.Reason.PLAYER
                    && player.isOnline()) {
                UUID playerId = player.getUniqueId();
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    if (!closing && player.isOnline()
                            && Bukkit.getPlayer(playerId) == player
                            && !sessions.containsKey(playerId)
                            && EconomyUiNavigation.isOrdinaryPlayerView(player)) {
                        plugin.openMainMenu(player);
                    }
                });
            }
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        sellerNames.remember(
                event.getPlayer().getUniqueId(), event.getPlayer().getName());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        searchInput.cancelPlayer(event.getPlayer(), false);
        sessions.remove(event.getPlayer().getUniqueId());
        transitioning.remove(event.getPlayer().getUniqueId());
        // The sort preference deliberately survives logout.
        preferences.flush();
    }

    @EventHandler
    public void onTeleport(PlayerTeleportEvent event) {
        searchInput.cancelPlayer(event.getPlayer(), false);
    }

    @EventHandler
    public void onMove(PlayerMoveEvent event) {
        if (event.hasChangedBlock()
                && searchInput.isUsing(event.getPlayer(), AuctionSearchInputMode.SIGN)) {
            searchInput.cancelPlayer(event.getPlayer(), false);
        }
    }

    private void rebuildIndex(UUID waiterOwner, Runnable waiter) {
        rebuildIndex(waiterOwner, waiter, false);
    }

    /**
     * @param keepServing true to keep browsing on the current index while the
     *     rebuild reads SQLite (a Refresh resync); false when the current index
     *     is not trustworthy and browsing must wait for the rebuild.
     */
    private void rebuildIndex(UUID waiterOwner, Runnable waiter, boolean keepServing) {
        requireMain();
        if (waiter != null) {
            rebuildWaiters.put(waiterOwner, waiter);
        }
        synchronized (rebuildJournal) {
            if (!rebuilding.compareAndSet(false, true)) {
                if (!keepServing) {
                    markIndexUntrusted();
                }
                return;
            }
            rebuildJournal.clear();
        }
        rebuildKeepsServing = keepServing && indexReady;
        if (!keepServing) {
            markIndexUntrusted();
        }
        loadIndexPage(++rebuildToken, Optional.empty(), new LinkedHashMap<>());
    }

    /**
     * The current index can no longer be trusted (startup, recovery after an
     * uncertain purchase). The rebuild that follows is a recovery, so its
     * completion is announced at INFO again.
     */
    private void markIndexUntrusted() {
        indexReady = false;
        readyAnnounced = false;
        rebuildKeepsServing = false;
    }

    /**
     * Installs a completed rebuild, then re-applies every live mutation that
     * happened while its pages were being read. Package-private for tests.
     */
    void completeRebuild(java.util.Collection<AuctionIndexedListing> rebuilt) {
        synchronized (rebuildJournal) {
            index.replace(rebuilt);
            for (Map.Entry<UUID, Optional<AuctionIndexedListing>> change
                    : rebuildJournal.entrySet()) {
                if (change.getValue().isPresent()) {
                    index.upsert(change.getValue().get());
                } else {
                    index.remove(change.getKey());
                }
            }
            rebuildJournal.clear();
            rebuilding.set(false);
        }
        indexReady = true;
    }

    private void loadIndexPage(
            long token,
            Optional<AuctionPageCursor> cursor,
            LinkedHashMap<UUID, AuctionIndexedListing> accumulator
    ) {
        int batchSize = config.search().rebuildBatchSize();
        persistence().activeListings(new AuctionPageRequest(
                AuctionListingSort.RECENTLY_LISTED, cursor, batchSize))
                .whenComplete((rows, failure) -> onMain(() -> {
                    if (closing) {
                        synchronized (rebuildJournal) {
                            rebuildJournal.clear();
                            rebuilding.set(false);
                        }
                        return;
                    }
                    if (token != rebuildToken) {
                        // Superseded: failIndex or a newer rebuild owns the state.
                        return;
                    }
                    if (failure != null || rows == null) {
                        if (rebuildKeepsServing && indexReady) {
                            abandonResync(failure);
                        } else {
                            failIndex("Auction index rebuild could not read SQLite.", failure);
                        }
                        return;
                    }
                    for (AuctionListingSnapshot listing : rows) {
                        if (accumulator.size() >= config.search().maximumIndexedListings()) {
                            failIndex("Auction index capacity exceeded; browsing failed closed.", null);
                            return;
                        }
                        AuctionIndexedListing mapped = mapChecked(listing);
                        if (mapped == null) {
                            failIndex(
                                    "Auction index found an invalid active escrow listing.", null);
                            return;
                        }
                        accumulator.put(mapped.listingId(), mapped);
                    }
                    if (rows.size() == batchSize) {
                        AuctionListingSnapshot last = rows.getLast();
                        loadIndexPage(token, Optional.of(new AuctionPageRequest(
                                AuctionListingSort.RECENTLY_LISTED,
                                Optional.empty(), batchSize).cursorFor(last)), accumulator);
                    } else {
                        try {
                            completeRebuild(accumulator.values());
                        } catch (IllegalArgumentException | IllegalStateException exception) {
                            failIndex("Auction index capacity exceeded; browsing failed closed.",
                                    exception);
                            return;
                        }
                        List<Runnable> waiters =
                                List.copyOf(rebuildWaiters.values());
                        rebuildWaiters.clear();
                        waiters.forEach(Runnable::run);
                        // Announce readiness once per startup or recovery; routine
                        // Refresh resyncs would otherwise flood the console.
                        String ready = "Auction search index READY with " + index.size()
                                + " active listings.";
                        if (readyAnnounced) {
                            plugin.getLogger().fine(ready);
                        } else {
                            readyAnnounced = true;
                            plugin.getLogger().info(ready);
                        }
                    }
                }));
    }

    private AuctionIndexedListing mapChecked(AuctionListingSnapshot listing) {
        ItemStack item = deserializeChecked(listing);
        if (item == null || !listing.materialKey().equals(item.getType().getKey().toString())
                || listing.quantity() != item.getAmount()) {
            return null;
        }
        return AuctionIndexMapper.map(listing, item);
    }

    private ItemStack deserializeChecked(AuctionListingSnapshot listing) {
        try {
            byte[] bytes = listing.itemBytes();
            if (!MessageDigest.isEqual(sha256(bytes), listing.itemSha256())) {
                return null;
            }
            return ItemStack.deserializeBytes(bytes);
        } catch (RuntimeException exception) {
            plugin.getLogger().log(
                    Level.SEVERE, "Auction listing escrow item is unreadable.", exception);
            return null;
        }
    }

    private ItemStack deserializeChecked(AuctionDeliverySnapshot delivery) {
        try {
            byte[] bytes = delivery.itemBytes();
            if (!MessageDigest.isEqual(sha256(bytes), delivery.itemSha256())) {
                return null;
            }
            return ItemStack.deserializeBytes(bytes);
        } catch (RuntimeException exception) {
            plugin.getLogger().log(
                    Level.SEVERE, "Auction delivery item is unreadable.", exception);
            return null;
        }
    }

    /**
     * A Refresh resync could not read SQLite. The index it was checking was
     * ready and every live mutation has kept updating it, so it keeps serving;
     * the next Refresh resync (or an explicit rebuild) tries again.
     */
    private void abandonResync(Throwable failure) {
        rebuildToken++;
        rebuildKeepsServing = false;
        synchronized (rebuildJournal) {
            rebuildJournal.clear();
            rebuilding.set(false);
        }
        plugin.getLogger().log(Level.WARNING,
                "Auction index resync could not read SQLite; the current index keeps serving.",
                failure);
    }

    private void failIndex(String message, Throwable failure) {
        rebuildToken++;
        rebuildKeepsServing = false;
        indexReady = false;
        readyAnnounced = false;
        synchronized (rebuildJournal) {
            rebuildJournal.clear();
            rebuilding.set(false);
        }
        rebuildWaiters.clear();
        if (failure == null) {
            plugin.getLogger().severe(message);
        } else {
            plugin.getLogger().log(Level.SEVERE, message, failure);
        }
    }

    private void replaceSession(Player player, GuiSession replacement) {
        GuiSession old = sessions.put(player.getUniqueId(), replacement);
        if (old != null && old.inventory != replacement.inventory) {
            transitioning.add(player.getUniqueId());
        }
    }

    private void closeForTransition(Player player, GuiSession session) {
        sessions.remove(player.getUniqueId(), session);
        transitioning.add(player.getUniqueId());
        player.closeInventory();
    }

    private boolean current(Player player, GuiSession session) {
        return !closing && player.isOnline()
                && sessions.get(player.getUniqueId()) == session;
    }

    private boolean available() {
        return !closing
                && moneyModule.service().map(MoneyService::state)
                .orElse(MoneyServiceState.FAILED) == MoneyServiceState.READY
                && moneyModule.auctionPersistence().isPresent();
    }

    private void returnToMainMenuAfterOpenFailure(
            Player player,
            AuctionBrowseContext requested
    ) {
        if (requested.origin() != EconomyUiOrigin.MAIN_MENU || !player.isOnline()) {
            return;
        }
        UUID playerId = player.getUniqueId();
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (!closing && player.isOnline() && Bukkit.getPlayer(playerId) == player
                    && !sessions.containsKey(playerId)
                    && EconomyUiNavigation.isOrdinaryPlayerView(player)) {
                plugin.openMainMenu(player);
            }
        });
    }

    private AuctionPersistenceService persistence() {
        return moneyModule.auctionPersistence().orElseThrow();
    }

    private <T> void submitQuery(
            Player player,
            java.util.concurrent.Callable<T> task,
            java.util.function.Consumer<T> success
    ) {
        try {
            queryExecutor.execute(() -> {
                try {
                    T result = task.call();
                    onMain(() -> success.accept(result));
                } catch (Exception exception) {
                    onMain(() -> {
                        plugin.getLogger().log(
                                Level.WARNING, "Auction search query failed.", exception);
                        message(player, AuctionMessageKey.STORAGE_UNAVAILABLE, Map.of());
                    });
                }
            });
        } catch (RejectedExecutionException exception) {
            message(player, AuctionMessageKey.STORAGE_UNAVAILABLE, Map.of());
        }
    }

    private ItemStack button(
            AuctionButtonConfig configured,
            Map<String, String> placeholders
    ) {
        return button(configured, placeholders, Map.of());
    }

    private ItemStack button(
            AuctionButtonConfig configured,
            Map<String, String> placeholders,
            Map<String, Component> componentPlaceholders
    ) {
        ItemStack item = new ItemStack(configured.material());
        ItemMeta meta = item.getItemMeta();
        meta.customName(ConfigText.item(
                configured.name(), placeholders, componentPlaceholders));
        meta.lore(configured.lore().stream()
                .map(line -> ConfigText.item(
                        line, placeholders, componentPlaceholders))
                .toList());
        meta.getPersistentDataContainer().set(
                new NamespacedKey(plugin, "sell_ui_control"),
                PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack searchButton(
            AuctionButtonConfig configured,
            Map<String, String> placeholders,
            boolean queryActive
    ) {
        ItemStack item = new ItemStack(configured.material());
        ItemMeta meta = item.getItemMeta();
        meta.customName(ConfigText.item(configured.name(), placeholders));
        meta.lore(configured.lore().stream()
                .filter(line -> queryActive || !line.contains(QUERY_CLEAR_MARKER))
                .map(line -> ConfigText.item(
                        line.replace(QUERY_CLEAR_MARKER, ""), placeholders))
                .toList());
        meta.getPersistentDataContainer().set(
                new NamespacedKey(plugin, "sell_ui_control"),
                PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(meta);
        return item;
    }

    private void message(
            CommandSender sender,
            AuctionMessageKey key,
            Map<String, String> replacements
    ) {
        AuctionMessage configured = config.message(key);
        if (configured.delivery() == AuctionMessageDelivery.DISABLED) {
            return;
        }
        Component component = ConfigText.parse(configured.text(), replacements);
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

    private String sellerName(UUID sellerId) {
        return sellerNames.resolve(
                sellerId, config.browse().listingDisplay().unknownSeller());
    }

    private static AuctionListingSort nextSort(AuctionListingSort current) {
        return switch (current) {
            case LOWEST_PRICE -> AuctionListingSort.HIGHEST_PRICE;
            case HIGHEST_PRICE -> AuctionListingSort.RECENTLY_LISTED;
            case RECENTLY_LISTED -> AuctionListingSort.LOWEST_PRICE;
        };
    }

    private String mark(boolean selected) {
        return config.uiText().marker(selected);
    }

    @SuppressWarnings("deprecation")
    private void updateTitle(
            Player player,
            GuiSession session,
            String configured,
            Map<String, String> replacements
    ) {
        if (current(player, session)
                && player.getOpenInventory().getTopInventory() == session.inventory) {
            player.getOpenInventory().setTitle(
                    ConfigText.legacySection(configured, replacements));
        }
    }

    private static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 unavailable.", exception);
        }
    }

    private void onMain(Runnable action) {
        if (!plugin.isEnabled() || closing) {
            return;
        }
        if (Bukkit.isPrimaryThread()) {
            action.run();
        } else {
            plugin.getServer().getScheduler().runTask(plugin, action);
        }
    }

    private static void requireMain() {
        if (!Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("Auction GUI work must run on the Paper main thread.");
        }
    }

    boolean reloadSafe() {
        requireMain();
        return transitioning.isEmpty()
                && sessions.values().stream().noneMatch(
                        session -> session.processing.get());
    }

    @Override
    public void close() {
        requireMain();
        closing = true;
        if (countdownTask != null) {
            countdownTask.cancel();
            countdownTask = null;
        }
        searchInput.close();
        for (Map.Entry<UUID, GuiSession> entry : List.copyOf(sessions.entrySet())) {
            Player player = Bukkit.getPlayer(entry.getKey());
            if (player != null && player.isOnline()
                    && player.getOpenInventory().getTopInventory()
                    == entry.getValue().inventory) {
                player.closeInventory();
            }
        }
        sessions.clear();
        preferences.flush();
        transitioning.clear();
        rebuildWaiters.clear();
        HandlerList.unregisterAll(this);
        queryExecutor.shutdown();
        try {
            if (!queryExecutor.awaitTermination(
                    config.shutdownTimeoutMillis(), TimeUnit.MILLISECONDS)) {
                queryExecutor.shutdownNow();
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            queryExecutor.shutdownNow();
        }
    }

    private static final class GuiSession {
        private final UUID id;
        private final AuctionGuiType type;
        private final Inventory inventory;
        private final AuctionBrowseContext back;
        private final AtomicBoolean processing = new AtomicBoolean();
        private final List<AuctionListingSnapshot> rows = new ArrayList<>();
        private final List<AuctionDeliverySnapshot> claims = new ArrayList<>();
        private final List<DisplayedListing> displayed = new ArrayList<>();
        private AuctionBrowseContext browse;
        private AuctionYoursFilter yoursFilter;
        private int yoursPage;
        private int yoursPages = 1;
        private int browsePages = 1;
        private long generation;
        private boolean expiryRefreshPending;

        private GuiSession(
                UUID id,
                AuctionGuiType type,
                Inventory inventory,
                AuctionBrowseContext browse,
                AuctionBrowseContext back,
                AuctionYoursFilter yoursFilter
        ) {
            this.id = id;
            this.type = type;
            this.inventory = inventory;
            this.browse = browse;
            this.back = back;
            this.yoursFilter = yoursFilter;
        }
    }

    private static final class DisplayedListing {
        private final int slot;
        private final AuctionListingSnapshot listing;
        private final ItemStack source;
        private final AuctionListingRenderState renderState =
                new AuctionListingRenderState();

        private DisplayedListing(
                int slot,
                AuctionListingSnapshot listing,
                ItemStack source
        ) {
            this.slot = slot;
            this.listing = listing;
            this.source = source;
        }
    }
}
