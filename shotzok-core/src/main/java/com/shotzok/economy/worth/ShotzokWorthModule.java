package com.shotzok.economy.worth;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.sound.ConfiguredSound;
import com.shotzok.core.text.ConfigText;
import com.shotzok.economy.auction.AuctionAdaptiveSearchInput;
import com.shotzok.economy.auction.AuctionButtonConfig;
import com.shotzok.economy.auction.AuctionMessageDelivery;
import com.shotzok.economy.auction.AuctionSearchInputMode;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.sell.SellPriceSnapshot;
import com.shotzok.economy.sell.SellValueFormatter;
import com.shotzok.economy.sell.ShotzokSellModule;
import com.shotzok.settings.ClientSupport;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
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
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.PrepareAnvilEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/** Read-only, RAM-backed item-price browser for the authoritative Sell catalogue. */
public final class ShotzokWorthModule implements Listener {
    private static final int PAGE_SIZE = 45;
    private static final String CLEAR_MARKER = "%query-clear%";
    private static final String RELOAD_PERMISSION = "shotzokcore.worth.reload";

    private final ShotzokCorePlugin plugin;
    private final ShotzokSellModule sell;
    private final ClientSupport clients;
    private final WorthConfigLoader configLoader;
    private final WorthCatalogue catalogue = new WorthCatalogue();
    private final Map<UUID, Session> sessions = new HashMap<>();
    private final NamespacedKey controlKey;

    private WorthConfig config;
    private AuctionAdaptiveSearchInput<WorthBrowseContext> searchInput;
    private boolean accepting;

    public ShotzokWorthModule(
            ShotzokCorePlugin plugin,
            ShotzokSellModule sell,
            ClientSupport clients
    ) {
        this.plugin = plugin;
        this.sell = sell;
        this.clients = clients;
        this.configLoader = new WorthConfigLoader(plugin);
        this.controlKey = new NamespacedKey(plugin, "sell_ui_control");
    }

    public void onEnable() {
        requireMain();
        try {
            config = configLoader.load();
        } catch (IOException | RuntimeException exception) {
            plugin.getLogger().log(Level.SEVERE,
                    "Worth is unavailable because worth.yml failed validation.", exception);
            return;
        }
        if (!config.enabled()) {
            return;
        }
        searchInput = createSearchInput(config);
        accepting = true;
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getLogger().info(
                "Worth item-price catalogue enabled from the immutable Sell snapshot.");
    }

    private AuctionAdaptiveSearchInput<WorthBrowseContext> createSearchInput(
            WorthConfig value
    ) {
        return new AuctionAdaptiveSearchInput<>(
                plugin,
                clients,
                value.searchInput(),
                value.maximumQueryLength(),
                WorthBrowseContext::query,
                result -> {
                    play(result.player(), value.sounds().search());
                    open(result.player(), result.context().withQuery(result.query()));
                },
                (player, context) -> {
                    play(player, value.sounds().back());
                    open(player, context);
                },
                this::openAnvil);
    }

    public void onDisable() {
        requireMain();
        accepting = false;
        if (searchInput != null) {
            searchInput.close();
            searchInput = null;
        }
        sessions.clear();
        HandlerList.unregisterAll(this);
    }

    public boolean onCommand(CommandSender sender, String[] args) {
        requireMain();
        if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
            reloadConfig(sender);
            return true;
        }
        if (!(sender instanceof Player player)) {
            message(sender, WorthMessageKey.PLAYER_ONLY, Map.of());
            return true;
        }
        if (!accepting || config == null || !sell.isCatalogueReady()) {
            message(player, WorthMessageKey.UNAVAILABLE, Map.of());
            if (config != null) {
                play(player, config.sounds().failure());
            }
            return true;
        }
        if (!player.hasPermission(config.permission())) {
            message(player, WorthMessageKey.NO_PERMISSION, Map.of());
            return true;
        }
        String query = WorthConfigLoader.normalize(String.join(" ", args));
        if (query.length() > config.maximumQueryLength()) {
            message(player, WorthMessageKey.INVALID_SEARCH, Map.of());
            play(player, config.sounds().failure());
            return true;
        }
        if (query.isBlank()) {
            open(player, initialContext());
            play(player, config.sounds().open());
            return true;
        }
        List<WorthEntry> matches = matches(query, entries());
        if (matches.isEmpty()) {
            message(player, WorthMessageKey.NO_MATCH, Map.of("%query%", query));
            play(player, config.sounds().failure());
        } else if (matches.size() == 1) {
            WorthEntry entry = matches.getFirst();
            message(player, WorthMessageKey.PRICE, Map.of(
                    "%item%", entry.displayName(),
                    "%price%", money(entry.unitPrice())));
            play(player, config.sounds().success());
        } else {
            open(player, initialContext().withQuery(query));
            play(player, config.sounds().search());
        }
        return true;
    }

    public List<String> onTabComplete(CommandSender sender, String[] args) {
        if (args.length == 1 && sender.hasPermission(RELOAD_PERMISSION)
                && "reload".startsWith(args[0].toLowerCase(Locale.ROOT))) {
            return List.of("reload");
        }
        if (!(sender instanceof Player player) || config == null || !accepting
                || !sell.isCatalogueReady()
                || !player.hasPermission(config.permission()) || args.length == 0) {
            return List.of();
        }
        String query = WorthConfigLoader.normalize(String.join(" ", args));
        if (query.isBlank()) {
            return List.of();
        }
        return entries().stream()
                .map(WorthEntry::normalizedName)
                .filter(name -> name.startsWith(query))
                .limit(30)
                .toList();
    }

    private void reloadConfig(CommandSender sender) {
        if (!sender.hasPermission(RELOAD_PERMISSION)) {
            sender.sendMessage(ConfigText.parse("&cYou do not have permission."));
            return;
        }
        if (config == null || !accepting) {
            sender.sendMessage(ConfigText.parse(
                    "&cWorth is not active; fix worth.yml and restart the server."));
            return;
        }

        WorthConfig candidate;
        try {
            candidate = configLoader.load();
            if (candidate.enabled() != config.enabled()) {
                sender.sendMessage(ConfigText.parse(
                        "&eChanging Worth enabled state requires a full restart."));
                return;
            }
        } catch (IOException | RuntimeException exception) {
            plugin.getLogger().log(Level.SEVERE,
                    "Worth reload rejected; the previous immutable config remains active.",
                    exception);
            sender.sendMessage(ConfigText.parse(
                    "&cWorth reload failed. The old config is still active; check console."));
            return;
        }

        closeOpenViews();
        AuctionAdaptiveSearchInput<WorthBrowseContext> previousInput = searchInput;
        searchInput = createSearchInput(candidate);
        config = candidate;
        if (previousInput != null) {
            previousInput.close();
        }
        sender.sendMessage(ConfigText.parse("&aWorth config reloaded safely."));
        plugin.getLogger().info("Worth config reloaded safely.");
    }

    public void sellCatalogueReloaded() {
        requireMain();
        closeOpenViews();
    }

    private void closeOpenViews() {
        for (Map.Entry<UUID, Session> entry : List.copyOf(sessions.entrySet())) {
            Player player = Bukkit.getPlayer(entry.getKey());
            if (player != null && player.isOnline()
                    && player.getOpenInventory().getTopInventory()
                    == entry.getValue().inventory()) {
                player.closeInventory();
            }
        }
        sessions.clear();
    }

    private WorthBrowseContext initialContext() {
        return new WorthBrowseContext("", WorthCategory.ALL, WorthSort.BY_NAME, 0);
    }

    private List<WorthEntry> entries() {
        SellPriceSnapshot snapshot = sell.priceSnapshot();
        return catalogue.entries(snapshot);
    }

    private void open(Player player, WorthBrowseContext requested) {
        requireMain();
        if (!accepting || !sell.isCatalogueReady()) {
            message(player, WorthMessageKey.UNAVAILABLE, Map.of());
            return;
        }
        if (requested.query().length() > config.maximumQueryLength()) {
            message(player, WorthMessageKey.INVALID_SEARCH, Map.of());
            return;
        }
        List<WorthEntry> filtered = filtered(requested, entries());
        int pages = Math.max(1, (filtered.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        WorthBrowseContext context = requested.withPage(
                Math.min(requested.page(), pages - 1));
        UUID id = UUID.randomUUID();
        Holder holder = new Holder(id, false);
        Map<String, String> pageTokens = pageTokens(context.page(), pages);
        Inventory inventory = Bukkit.createInventory(
                holder, 54, ConfigText.parse(config.gui().title(), pageTokens));
        holder.attach(inventory);
        Session session = new Session(id, inventory, context, pages, false);
        sessions.put(player.getUniqueId(), session);
        render(session, filtered);
        player.openInventory(inventory);
    }

    private void render(Session session, List<WorthEntry> filtered) {
        WorthGuiConfig gui = config.gui();
        for (int slot = 0; slot < 54; slot++) {
            session.inventory.setItem(slot, null);
        }
        int start = session.context.page() * PAGE_SIZE;
        for (int slot = 0; slot < PAGE_SIZE && start + slot < filtered.size(); slot++) {
            session.inventory.setItem(slot, display(filtered.get(start + slot)));
        }
        Map<String, String> page = pageTokens(session.context.page(), session.pages);
        for (int slot = 45; slot < 54; slot++) {
            session.inventory.setItem(
                    slot, gui.fillerEnabled() ? button(gui.filler(), page, false) : null);
        }
        boolean queryActive = !session.context.query().isBlank();
        Map<String, String> searchTokens = new HashMap<>(page);
        searchTokens.put("%query%", queryActive
                ? session.context.query() : gui.searchNone());
        session.inventory.setItem(gui.searchSlot(),
                button(gui.search(), searchTokens, !queryActive));
        session.inventory.setItem(gui.filterSlot(), filterButton(session.context, page));
        session.inventory.setItem(gui.previousSlot(), button(gui.previous(), page, false));
        session.inventory.setItem(gui.refreshSlot(), button(gui.refresh(), page, false));
        session.inventory.setItem(gui.nextSlot(), button(gui.next(), page, false));
        session.inventory.setItem(gui.sortSlot(), sortButton(session.context, page));
    }

    private ItemStack display(WorthEntry entry) {
        ItemStack item = new ItemStack(entry.material());
        ItemMeta meta = item.getItemMeta();
        meta.lore(List.of(ConfigText.item(
                config.gui().priceLore(), Map.of("%price%", money(entry.unitPrice())))));
        markControl(meta);
        item.setItemMeta(meta);
        return item;
    }

    private ItemStack filterButton(WorthBrowseContext context, Map<String, String> page) {
        Map<String, Component> marks = new HashMap<>();
        for (WorthCategory category : WorthCategory.values()) {
            marks.put("%" + category.name().toLowerCase(Locale.ROOT) + "%",
                    ConfigText.parse(mark(category == context.category())));
        }
        return button(config.gui().filter(), page, marks, false);
    }

    private ItemStack sortButton(WorthBrowseContext context, Map<String, String> page) {
        Map<String, Component> marks = Map.of(
                "%name%", ConfigText.parse(mark(context.sort() == WorthSort.BY_NAME)),
                "%highest%", ConfigText.parse(mark(
                        context.sort() == WorthSort.HIGHEST_PRICE)),
                "%lowest%", ConfigText.parse(mark(
                        context.sort() == WorthSort.LOWEST_PRICE)));
        return button(config.gui().sort(), page, marks, false);
    }

    private ItemStack button(
            AuctionButtonConfig configured,
            Map<String, String> tokens,
            boolean hideClearLine
    ) {
        return button(configured, tokens, Map.of(), hideClearLine);
    }

    private ItemStack button(
            AuctionButtonConfig configured,
            Map<String, String> tokens,
            Map<String, Component> components,
            boolean hideClearLine
    ) {
        ItemStack item = new ItemStack(configured.material());
        ItemMeta meta = item.getItemMeta();
        meta.customName(ConfigText.item(configured.name(), tokens, components));
        meta.lore(configured.lore().stream()
                .filter(line -> !hideClearLine || !line.contains(CLEAR_MARKER))
                .map(line -> ConfigText.item(
                        line.replace(CLEAR_MARKER, ""), tokens, components))
                .toList());
        markControl(meta);
        item.setItemMeta(meta);
        return item;
    }

    private void markControl(ItemMeta meta) {
        meta.getPersistentDataContainer().set(controlKey, PersistentDataType.BYTE, (byte) 1);
    }

    private List<WorthEntry> filtered(
            WorthBrowseContext context,
            List<WorthEntry> source
    ) {
        List<WorthEntry> result = new ArrayList<>(matches(context.query(), source).stream()
                .filter(entry -> entry.categories().contains(context.category()))
                .toList());
        Comparator<WorthEntry> comparator = switch (context.sort()) {
            case BY_NAME -> Comparator.comparing(WorthEntry::normalizedName);
            case HIGHEST_PRICE -> Comparator.comparing(WorthEntry::unitPrice).reversed()
                    .thenComparing(WorthEntry::normalizedName);
            case LOWEST_PRICE -> Comparator.comparing(WorthEntry::unitPrice)
                    .thenComparing(WorthEntry::normalizedName);
        };
        result.sort(comparator);
        return List.copyOf(result);
    }

    private List<WorthEntry> matches(String query, List<WorthEntry> source) {
        String normalized = WorthConfigLoader.normalize(query);
        if (normalized.isBlank()) {
            return source;
        }
        Material alias = config.aliases().get(normalized);
        if (alias != null) {
            return source.stream().filter(entry -> entry.material() == alias).toList();
        }
        String canonical = normalized.replace(' ', '_').toUpperCase(Locale.ROOT);
        Optional<WorthEntry> exact = source.stream()
                .filter(entry -> entry.material().name().equals(canonical))
                .findFirst();
        if (exact.isPresent()) {
            return List.of(exact.orElseThrow());
        }
        String[] words = normalized.split(" ");
        return source.stream()
                .filter(entry -> java.util.Arrays.stream(words)
                        .allMatch(entry.normalizedName()::contains))
                .toList();
    }

    private void openAnvil(Player player, WorthBrowseContext context) {
        UUID id = UUID.randomUUID();
        Holder holder = new Holder(id, true);
        Inventory inventory = Bukkit.createInventory(
                holder,
                org.bukkit.event.inventory.InventoryType.ANVIL,
                ConfigText.parse(config.searchInput().dialogTitle()));
        holder.attach(inventory);
        ItemStack input = button(config.gui().search(), Map.of(
                "%query%", context.query().isBlank()
                        ? config.gui().searchNone() : context.query()), true);
        ItemMeta meta = input.getItemMeta();
        meta.customName(Component.text(context.query().isBlank()
                ? config.gui().searchPlaceholder() : context.query()));
        input.setItemMeta(meta);
        inventory.setItem(0, input);
        sessions.put(player.getUniqueId(), new Session(id, inventory, context, 1, true));
        player.openInventory(inventory);
    }

    @EventHandler
    public void onPrepareAnvil(PrepareAnvilEvent event) {
        if (!(event.getView().getPlayer() instanceof Player player)) {
            return;
        }
        Session session = sessions.get(player.getUniqueId());
        if (session == null || !session.anvil
                || event.getView().getTopInventory() != session.inventory) {
            return;
        }
        ItemStack source = session.inventory.getItem(0);
        if (source != null) {
            event.setResult(source.clone());
            event.getView().setRepairCost(0);
        }
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)
                || !(event.getView().getTopInventory().getHolder() instanceof Holder holder)) {
            return;
        }
        event.setCancelled(true);
        Session session = sessions.get(player.getUniqueId());
        if (session == null || !session.id.equals(holder.id)
                || session.inventory != event.getView().getTopInventory()) {
            return;
        }
        if (session.anvil) {
            if (event.getRawSlot() == 2
                    && event.getView() instanceof org.bukkit.inventory.view.AnvilView anvil) {
                String query = Optional.ofNullable(anvil.getRenameText()).orElse("");
                play(player, config.sounds().search());
                open(player, session.context.withQuery(query));
            }
            return;
        }
        if (event.getClickedInventory() != session.inventory) {
            return;
        }
        WorthGuiConfig gui = config.gui();
        int slot = event.getSlot();
        if (slot == gui.searchSlot()) {
            if (event.isRightClick() && !session.context.query().isBlank()) {
                play(player, config.sounds().search());
                open(player, session.context.withQuery(""));
            } else if (event.isLeftClick()) {
                play(player, config.sounds().search());
                player.closeInventory();
                searchInput.open(player, session.context);
            }
        } else if (slot == gui.filterSlot()) {
            play(player, config.sounds().filter());
            open(player, session.context.withCategory(session.context.category().next()));
        } else if (slot == gui.sortSlot()) {
            play(player, config.sounds().sort());
            open(player, session.context.withSort(session.context.sort().next()));
        } else if (slot == gui.previousSlot() && session.context.page() > 0) {
            play(player, config.sounds().pagePrevious());
            open(player, session.context.withPage(session.context.page() - 1));
        } else if (slot == gui.nextSlot() && session.context.page() + 1 < session.pages) {
            play(player, config.sounds().pageNext());
            open(player, session.context.withPage(session.context.page() + 1));
        } else if (slot == gui.refreshSlot()) {
            play(player, config.sounds().refresh());
            open(player, session.context);
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Holder
                && event.getRawSlots().stream().anyMatch(slot -> slot < event.getView()
                .getTopInventory().getSize())) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        if (searchInput != null) {
            searchInput.cancelPlayer(event.getPlayer(), false);
        }
        sessions.remove(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onTeleport(PlayerTeleportEvent event) {
        if (searchInput != null) {
            searchInput.cancelPlayer(event.getPlayer(), false);
        }
    }

    @EventHandler
    public void onMove(PlayerMoveEvent event) {
        if (event.hasChangedBlock() && searchInput != null
                && searchInput.isUsing(event.getPlayer(), AuctionSearchInputMode.SIGN)) {
            searchInput.cancelPlayer(event.getPlayer(), false);
        }
    }

    private void message(
            CommandSender sender,
            WorthMessageKey key,
            Map<String, String> tokens
    ) {
        WorthMessage configured = config == null
                ? new WorthMessage("<red>Item prices are unavailable.",
                AuctionMessageDelivery.CHAT)
                : config.message(key);
        if (configured.delivery() == AuctionMessageDelivery.DISABLED) {
            return;
        }
        Component component = ConfigText.parse(configured.text(), tokens);
        if (configured.delivery() == AuctionMessageDelivery.ACTION_BAR
                && sender instanceof Player player) {
            player.sendActionBar(component);
        } else {
            sender.sendMessage(component);
        }
    }

    private static void play(Player player, ConfiguredSound configured) {
        configured.play(player);
    }

    private static Map<String, String> pageTokens(int page, int pages) {
        return Map.of(
                "%page%", String.valueOf(page + 1),
                "%pages%", String.valueOf(pages));
    }

    /**
     * Uses sell.yml's currency-symbol, the same source /sell formats with.
     * Every caller is behind {@code sell.isCatalogueReady()}, which guarantees
     * the Sell config is loaded.
     */
    private String money(MoneyAmount amount) {
        return SellValueFormatter.compact(amount, sell.currencySymbol());
    }

    private String mark(boolean selected) {
        WorthGuiConfig gui = config.gui();
        return selected ? gui.selectedMark() : gui.unselectedMark();
    }

    private static void requireMain() {
        if (!Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("Worth GUI work must run on the Paper main thread.");
        }
    }

    private static final class Holder implements InventoryHolder {
        private final UUID id;
        private final boolean anvil;
        private Inventory inventory;

        private Holder(UUID id, boolean anvil) {
            this.id = id;
            this.anvil = anvil;
        }

        private void attach(Inventory value) {
            inventory = value;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private record Session(
            UUID id,
            Inventory inventory,
            WorthBrowseContext context,
            int pages,
            boolean anvil
    ) {
    }
}
