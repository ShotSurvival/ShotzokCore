package com.shotzok.advancementxp.gui;

import com.shotzok.core.ui.PlayerHeads;
import com.shotzok.advancementxp.config.PluginConfig;
import com.shotzok.advancementxp.data.PlayerData;
import com.shotzok.advancementxp.data.PlayerDataService;
import com.shotzok.advancementxp.data.TopCache;
import com.shotzok.advancementxp.service.LevelService;
import com.shotzok.core.text.ConfigText;
import com.shotzok.core.text.ConfiguredLore;
import com.shotzok.economy.presentation.MoneyPresentationService;
import com.shotzok.economy.sell.SellValueFormatter;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;

public final class LeaderboardMenu implements Listener {
    private static final String EXCELLENT_ECONOMY_API = "su.nightexpress.excellenteconomy.api.ExcellentEconomyAPI";

    private final org.bukkit.plugin.java.JavaPlugin plugin;
    private PluginConfig config;
    private final PlayerDataService playerDataService;
    private final LevelService levelService;
    private final TopCache topCache;
    private final Map<String, List<LeaderboardEntry>> economyCache = new HashMap<>();
    private final Set<String> economyRefreshes = new HashSet<>();
    private final Map<String, List<LeaderboardEntry>> statisticCache = new HashMap<>();
    private final Set<String> statisticRefreshes = new HashSet<>();
    private LevelMenu levelMenu;

    public LeaderboardMenu(org.bukkit.plugin.java.JavaPlugin plugin, PluginConfig config, PlayerDataService playerDataService, LevelService levelService, TopCache topCache) {
        this.plugin = plugin;
        this.config = config;
        this.playerDataService = playerDataService;
        this.levelService = levelService;
        this.topCache = topCache;
    }

    public void setConfig(PluginConfig config) {
        this.config = config;
        economyCache.clear();
        economyRefreshes.clear();
        statisticCache.clear();
        statisticRefreshes.clear();
    }

    public void setLevelMenu(LevelMenu levelMenu) {
        this.levelMenu = levelMenu;
    }

    public void open(Player player) {
        open(player, 0);
    }

    public void open(Player player, boolean returnToMenu) {
        open(player, 0, returnToMenu);
    }

    public void open(Player player, int page) {
        open(player, page, false);
    }

    public void open(Player player, int page, boolean returnToMenu) {
        open(player, page, returnToMenu, false, false);
    }

    public void open(Player player, int page, boolean returnToMenu, boolean returnToLevel, boolean returnToBoards) {
        List<Integer> slots = topSlots();
        if (slots.isEmpty()) {
            return;
        }

        List<PlayerData> sorted = topCache.sorted();
        int maxPage = sorted.isEmpty() ? 0 : Math.max(0, (sorted.size() - 1) / slots.size());
        int safePage = Math.max(0, Math.min(page, maxPage));
        AdvancementMenuHolder holder = new AdvancementMenuHolder(AdvancementMenuHolder.Type.TOP, safePage, returnToMenu, returnToLevel, "", returnToBoards);
        Inventory inventory = Bukkit.createInventory(
                holder,
                menuSize("top-gui.size"),
                ConfigText.parse(
                        config.string("top-gui.title", "&8AdvancementXP Top"),
                        pageReplacements(safePage, maxPage)));
        holder.setInventory(inventory);

        fill(inventory, "top-gui.filler");

        int offset = safePage * slots.size();
        for (int index = 0; index < slots.size(); index++) {
            int sortedIndex = offset + index;
            if (sortedIndex >= sorted.size()) {
                break;
            }
            inventory.setItem(slots.get(index), topPlayerItem(sorted.get(sortedIndex), sortedIndex + 1));
        }

        renderPageButtons(inventory, safePage, maxPage);

        PlayerData own = playerDataService.get(player);
        inventory.setItem(config.integer("top-gui.own-slot", 49), ownTopItem(own, position(sorted, own)));
        player.openInventory(inventory);
    }

    public void openBoard(Player player, String boardId, boolean returnToMenu) {
        openBoard(player, boardId, 0, returnToMenu);
    }

    public void openBoard(Player player, String boardId, int page, boolean returnToMenu) {
        openBoard(player, boardId, page, returnToMenu, false, false);
    }

    public void openBoard(Player player, String boardId, int page, boolean returnToMenu, boolean returnToLevel, boolean returnToBoards) {
        LeaderboardDefinition board = board(boardId).orElse(null);
        if (board == null || board.type().equalsIgnoreCase("ADVANCEMENT_LEVEL")) {
            return;
        }
        List<Integer> slots = topSlots();
        if (slots.isEmpty()) {
            return;
        }

        List<LeaderboardEntry> entries = entries(board);
        int maxPage = entries.isEmpty() ? 0 : Math.max(0, (entries.size() - 1) / slots.size());
        int safePage = Math.max(0, Math.min(page, maxPage));
        AdvancementMenuHolder holder = new AdvancementMenuHolder(AdvancementMenuHolder.Type.TOP, safePage, returnToMenu, returnToLevel, board.id(), returnToBoards);
        Inventory inventory = Bukkit.createInventory(
                holder,
                menuSize("top-gui.size"),
                ConfigText.parse(
                        config.string(
                                "top-gui.generic-title",
                                "&8%board% Top &7(%page%/%max_page%)"),
                        Map.of(
                                "board", stripColorName(board.name()),
                                "page", String.valueOf(safePage + 1),
                                "max_page", String.valueOf(maxPage + 1))));
        holder.setInventory(inventory);
        fill(inventory, "top-gui.filler");

        int offset = safePage * slots.size();
        if (entries.isEmpty() && board.type().equalsIgnoreCase("SHOTZOK_MONEY")) {
            inventory.setItem(slots.getFirst(), item(
                    config.material(
                            "leaderboards-menu.money-unavailable-item.material",
                            Material.CLOCK),
                    config.string(
                            "leaderboards-menu.money-unavailable-item.name",
                            "&eMoney rankings are loading"),
                    config.stringList(
                            "leaderboards-menu.money-unavailable-item.lore"),
                    Map.of()));
        }
        for (int index = 0; index < slots.size(); index++) {
            int sortedIndex = offset + index;
            if (sortedIndex >= entries.size()) {
                break;
            }
            inventory.setItem(slots.get(index), genericPlayerItem(board, entries.get(sortedIndex), sortedIndex + 1));
        }

        renderPageButtons(inventory, safePage, maxPage);
        position(entries, player.getUniqueId()).ifPresent(position ->
                inventory.setItem(config.integer("top-gui.own-slot", 49), genericOwnItem(board, entries.get(position - 1), position)));
        player.openInventory(inventory);
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (!(event.getView().getTopInventory().getHolder() instanceof AdvancementMenuHolder holder)) {
            return;
        }
        if (holder.type() != AdvancementMenuHolder.Type.TOP) {
            return;
        }

        event.setCancelled(true);
        if (!player.hasPermission("advancementxp.top")) {
            player.closeInventory();
            return;
        }
        int slot = event.getRawSlot();
        if (slot < 0 || slot >= event.getView().getTopInventory().getSize()) {
            return;
        }

        if (!holder.boardId().isBlank()) {
            handleGenericClick(player, holder, slot);
            return;
        }

        if (slot == config.integer("top-gui.previous-slot", 45) && holder.page() > 0) {
            GuiSound.play(plugin, config, player, "top-gui.sounds.page-change");
            open(player, holder.page() - 1, holder.returnToMenu(), holder.returnToLevel(), holder.returnToBoards());
            return;
        }
        if (slot != config.integer("top-gui.next-slot", 53)) {
            return;
        }

        int entries = topCache.sorted().size();
        int slots = Math.max(1, topSlots().size());
        int maxPage = entries == 0 ? 0 : Math.max(0, (entries - 1) / slots);
        if (holder.page() < maxPage) {
            GuiSound.play(plugin, config, player, "top-gui.sounds.page-change");
            open(player, holder.page() + 1, holder.returnToMenu(), holder.returnToLevel(), holder.returnToBoards());
        }
    }

    private void handleGenericClick(Player player, AdvancementMenuHolder holder, int slot) {
        if (slot == config.integer("top-gui.previous-slot", 45) && holder.page() > 0) {
            GuiSound.play(plugin, config, player, "top-gui.sounds.page-change");
            openBoard(player, holder.boardId(), holder.page() - 1, holder.returnToMenu(), holder.returnToLevel(), holder.returnToBoards());
            return;
        }
        if (slot != config.integer("top-gui.next-slot", 53)) {
            return;
        }
        LeaderboardDefinition board = board(holder.boardId()).orElse(null);
        if (board == null) {
            return;
        }
        int entries = entries(board).size();
        int slots = Math.max(1, topSlots().size());
        int maxPage = entries == 0 ? 0 : Math.max(0, (entries - 1) / slots);
        if (holder.page() < maxPage) {
            GuiSound.play(plugin, config, player, "top-gui.sounds.page-change");
            openBoard(player, holder.boardId(), holder.page() + 1, holder.returnToMenu(), holder.returnToLevel(), holder.returnToBoards());
        }
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player player)) {
            return;
        }
        if (!(event.getView().getTopInventory().getHolder() instanceof AdvancementMenuHolder holder)) {
            return;
        }
        if (holder.type() != AdvancementMenuHolder.Type.TOP || (!holder.returnToMenu() && !holder.returnToBoards())) {
            return;
        }
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (player.getOpenInventory().getTopInventory().getHolder() instanceof AdvancementMenuHolder) {
                return;
            }
            if (holder.returnToBoards() && levelMenu != null) {
                if (holder.returnToLevel()) {
                    levelMenu.openLeaderboardsFromLevel(player, holder.returnToMenu());
                } else {
                    levelMenu.openLeaderboards(player, holder.returnToMenu());
                }
                return;
            }
            openMainMenu(player);
        });
    }

    private ItemStack topPlayerItem(PlayerData data, int position) {
        return playerItem("top-gui.player-item", data, topReplacements(data, position));
    }

    private ItemStack ownTopItem(PlayerData data, int position) {
        return playerItem("top-gui.own-item", data, topReplacements(data, position));
    }

    private ItemStack genericPlayerItem(LeaderboardDefinition board, LeaderboardEntry entry, int position) {
        return genericItem("top-gui.generic-player-item", board, entry, position);
    }

    private ItemStack genericOwnItem(LeaderboardDefinition board, LeaderboardEntry entry, int position) {
        return genericItem("top-gui.generic-own-item", board, entry, position);
    }

    private ItemStack genericItem(String path, LeaderboardDefinition board, LeaderboardEntry entry, int position) {
        ItemStack stack = new ItemStack(config.material(path + ".material", Material.PLAYER_HEAD));
        ItemMeta meta = stack.getItemMeta();
        if (meta instanceof SkullMeta skullMeta) {
            PlayerHeads.applyCachedSkin(skullMeta, entry.uuid());
        }
        meta.addItemFlags(ItemFlag.HIDE_ADDITIONAL_TOOLTIP);
        Map<String, String> replacements = Map.of(
                "position", String.valueOf(position),
                "player", entry.name(),
                "board", stripColorName(board.name()),
                "value", entry.displayValue()
        );
        meta.displayName(ConfigText.item(
                config.string(path + ".name", "&e#%position% &f%player%"),
                replacements));
        meta.lore(ConfiguredLore.renderItems(
                config.stringList(path + ".lore"), replacements));
        stack.setItemMeta(meta);
        return stack;
    }

    private ItemStack playerItem(String path, PlayerData data, Map<String, String> replacements) {
        ItemStack stack = new ItemStack(config.material(path + ".material", Material.PLAYER_HEAD));
        ItemMeta meta = stack.getItemMeta();
        if (meta instanceof SkullMeta skullMeta) {
            PlayerHeads.applyCachedSkin(skullMeta, data.uuid());
        }
        meta.displayName(ConfigText.item(
                config.string(path + ".name", "&e#%position% &f%player%"),
                replacements));
        meta.lore(ConfiguredLore.renderItems(
                config.stringList(path + ".lore"), replacements));
        stack.setItemMeta(meta);
        return stack;
    }

    private ItemStack item(Material material, String name, List<String> lore, Map<String, String> replacements) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(ConfigText.item(name, replacements));
        meta.lore(ConfiguredLore.renderItems(lore, replacements));
        stack.setItemMeta(meta);
        return stack;
    }

    private void renderPageButtons(Inventory inventory, int page, int maxPage) {
        int previousTarget = Math.max(1, page);
        int nextTarget = Math.min(maxPage + 1, page + 2);
        inventory.setItem(
                config.integer("top-gui.previous-slot", 45),
                item(
                        config.material("top-gui.previous-item.material", Material.ARROW),
                        config.string("top-gui.previous-item.name", "&ePrevious Page"),
                        config.stringList("top-gui.previous-item.lore"),
                        Map.of("page", String.valueOf(previousTarget))));
        inventory.setItem(
                config.integer("top-gui.next-slot", 53),
                item(
                        config.material("top-gui.next-item.material", Material.ARROW),
                        config.string("top-gui.next-item.name", "&eNext Page"),
                        config.stringList("top-gui.next-item.lore"),
                        Map.of("page", String.valueOf(nextTarget))));
    }

    private void fill(Inventory inventory, String path) {
        if (!config.bool(path + ".enabled", true)) {
            return;
        }
        ItemStack filler = item(config.material(path + ".material", Material.GRAY_STAINED_GLASS_PANE), config.string(path + ".name", " "), List.of(), Map.of());
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            inventory.setItem(slot, filler);
        }
    }

    private Map<String, String> topReplacements(PlayerData data, int position) {
        String name = data.name().isBlank() ? data.uuid().toString() : data.name();
        return Map.of(
                "position", String.valueOf(position),
                "player", name,
                "rebirths", String.valueOf(data.rebirths()),
                "level", String.valueOf(data.level()),
                "xp", String.valueOf(levelService.totalXp(data))
        );
    }

    private Map<String, String> pageReplacements(int page, int maxPage) {
        return Map.of(
                "page", String.valueOf(page + 1),
                "max_page", String.valueOf(maxPage + 1)
        );
    }

    private int position(List<PlayerData> sorted, PlayerData data) {
        for (int index = 0; index < sorted.size(); index++) {
            if (sorted.get(index).uuid().equals(data.uuid())) {
                return index + 1;
            }
        }
        return sorted.size() + 1;
    }

    private Optional<Integer> position(List<LeaderboardEntry> entries, UUID uuid) {
        for (int index = 0; index < entries.size(); index++) {
            if (entries.get(index).uuid().equals(uuid)) {
                return Optional.of(index + 1);
            }
        }
        return Optional.empty();
    }

    private List<Integer> topSlots() {
        List<Integer> slots = config.integerList("top-gui.slots");
        return slots.isEmpty()
                ? java.util.stream.IntStream.range(0, 45).boxed().toList()
                : slots;
    }

    private int menuSize(String path) {
        int size = config.integer(path, 54);
        return Math.max(9, Math.min(54, ((size + 8) / 9) * 9));
    }

    private void openMainMenu(Player player) {
        if (plugin instanceof com.shotzok.core.ShotzokCorePlugin core) {
            core.openMainMenu(player);
        }
    }

    public List<LeaderboardDefinition> boards() {
        List<LeaderboardDefinition> boards = new ArrayList<>();
        for (String id : config.keys("leaderboards-menu.entries")) {
            String path = "leaderboards-menu.entries." + id;
            if (!config.bool(path + ".enabled", true)) {
                continue;
            }
            boards.add(new LeaderboardDefinition(
                    id,
                    config.string(path + ".type", "ADVANCEMENT_LEVEL"),
                    config.string(path + ".name", id),
                    config.material(path + ".material", Material.WRITABLE_BOOK),
                    config.string(path + ".currency", ""),
                    config.string(path + ".statistic", ""),
                    config.integer(path + ".slot", fallbackBoardSlot(boards.size())),
                    true
            ));
        }
        return boards;
    }

    /** Reuses the existing async caches; this accessor is called only on the Paper thread. */
    public List<LeaderboardEntry> publicEntries(String id) {
        return board(id).map(this::entries).orElse(List.of());
    }

    private Optional<LeaderboardDefinition> board(String id) {
        return boards().stream().filter(board -> board.id().equalsIgnoreCase(id)).findFirst();
    }

    private int fallbackBoardSlot(int index) {
        List<Integer> slots = config.integerList("leaderboards-menu.entry-slots");
        if (!slots.isEmpty() && index < slots.size()) {
            return slots.get(index);
        }
        return 10 + index;
    }

    private List<LeaderboardEntry> entries(LeaderboardDefinition board) {
        String type = board.type().toUpperCase(java.util.Locale.ROOT);
        if ("SHOTZOK_MONEY".equals(type)) {
            return moneyEntries();
        }
        List<LeaderboardEntry> entries = switch (type) {
            case "EXCELLENT_ECONOMY" -> economyEntries(board.currency());
            case "VANILLA_STATISTIC" -> statisticEntries(board.statistic());
            default -> List.of();
        };
        return entries.stream()
                .filter(entry -> entry.value() > 0D)
                .sorted(Comparator.comparingDouble(LeaderboardEntry::value).reversed())
                .limit(Math.max(1, config.integer("leaderboards-menu.max-entries", 100)))
                .toList();
    }

    private List<LeaderboardEntry> moneyEntries() {
        if (!(plugin instanceof com.shotzok.core.ShotzokCorePlugin core)) {
            return List.of();
        }
        MoneyPresentationService projection = core.moneyPresentation().orElse(null);
        if (projection == null) {
            return List.of();
        }
        projection.refreshTop();
        MoneyPresentationService.TopSnapshot snapshot = projection.topSnapshot();
        if (!snapshot.available()) {
            return List.of();
        }
        int limit = Math.max(1, Math.min(200,
                config.integer("leaderboards-menu.max-entries", 100)));
        return snapshot.entries().stream()
                .limit(limit)
                .map(entry -> new LeaderboardEntry(
                        entry.playerId(),
                        entry.name(),
                        entry.balance().cents(),
                        SellValueFormatter.compact(entry.balance(), "$")))
                .toList();
    }

    private List<LeaderboardEntry> economyEntries(String currency) {
        if (currency == null || currency.isBlank()) {
            return List.of();
        }
        String cacheKey = currency.toLowerCase(java.util.Locale.ROOT);
        scheduleEconomyRefresh(currency, cacheKey);
        return economyCache.getOrDefault(cacheKey, List.of());
    }

    private void scheduleEconomyRefresh(String currency, String cacheKey) {
        if (economyRefreshes.contains(cacheKey)) {
            return;
        }
        Optional<EconomyBridge> economy = economy();
        if (economy.isEmpty() || !economy.get().hasCurrency(currency)) {
            economyCache.put(cacheKey, List.of());
            return;
        }
        if (!economyRefreshes.add(cacheKey)) {
            return;
        }
        EconomyBridge bridge = economy.get();
        List<UUID> uuids = new ArrayList<>(knownUuids());
        Map<UUID, String> names = new HashMap<>();
        for (UUID uuid : uuids) {
            names.put(uuid, playerName(uuid));
        }
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            List<LeaderboardEntry> refreshed = new ArrayList<>();
            for (UUID uuid : uuids) {
                double balance = bridge.balance(uuid, currency);
                refreshed.add(new LeaderboardEntry(uuid, names.getOrDefault(uuid, uuid.toString().substring(0, 8)), balance, format(balance)));
            }
            Bukkit.getScheduler().runTask(plugin, () -> {
                economyCache.put(cacheKey, refreshed);
                economyRefreshes.remove(cacheKey);
            });
        });
    }

    private List<LeaderboardEntry> statisticEntries(String statistic) {
        String cacheKey = statistic.toLowerCase(Locale.ROOT);
        scheduleStatisticRefresh(statistic, cacheKey);
        return statisticCache.getOrDefault(cacheKey, List.of());
    }

    private void scheduleStatisticRefresh(String statistic, String cacheKey) {
        if (!statisticRefreshes.add(cacheKey)) {
            return;
        }
        List<File> files = statFiles();
        Map<UUID, String> names = new HashMap<>();
        for (File file : files) {
            UUID uuid = uuidFromStatFile(file);
            if (uuid != null) {
                names.put(uuid, playerName(uuid));
            }
        }
        Pattern pattern = Pattern.compile("\"" + Pattern.quote(statistic) + "\"\\s*:\\s*(\\d+)");
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            List<LeaderboardEntry> refreshed = new ArrayList<>();
            for (File file : files) {
                UUID uuid = uuidFromStatFile(file);
                if (uuid == null) continue;
                long value = statValue(file, pattern);
                refreshed.add(new LeaderboardEntry(uuid, names.getOrDefault(uuid, uuid.toString().substring(0, 8)),
                        value, statisticDisplay(statistic, value)));
            }
            Bukkit.getScheduler().runTask(plugin, () -> {
                statisticCache.put(cacheKey, List.copyOf(refreshed));
                statisticRefreshes.remove(cacheKey);
            });
        });
    }

    private Set<UUID> knownUuids() {
        Set<UUID> uuids = new HashSet<>();
        for (PlayerData data : topCache.sorted()) {
            uuids.add(data.uuid());
        }
        for (File file : statFiles()) {
            UUID uuid = uuidFromStatFile(file);
            if (uuid != null) {
                uuids.add(uuid);
            }
        }
        Bukkit.getOnlinePlayers().forEach(player -> uuids.add(player.getUniqueId()));
        return uuids;
    }

    private List<File> statFiles() {
        if (Bukkit.getWorlds().isEmpty()) {
            return List.of();
        }
        File stats = new File(Bukkit.getWorlds().get(0).getWorldFolder(), "stats");
        File[] files = stats.listFiles((dir, name) -> name.endsWith(".json"));
        return files == null ? List.of() : List.of(files);
    }

    private UUID uuidFromStatFile(File file) {
        try {
            String name = file.getName();
            return UUID.fromString(name.substring(0, name.length() - ".json".length()));
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private long statValue(File file, Pattern pattern) {
        try {
            String raw = Files.readString(file.toPath());
            Matcher matcher = pattern.matcher(raw);
            return matcher.find() ? Long.parseLong(matcher.group(1)) : 0L;
        } catch (IOException | NumberFormatException exception) {
            return 0L;
        }
    }

    private String playerName(UUID uuid) {
        String cached = playerDataService.cachedName(uuid);
        if (!cached.isBlank()) {
            return cached;
        }
        OfflinePlayer player = Bukkit.getOfflinePlayer(uuid);
        String name = player.getName();
        return name == null || name.isBlank() ? uuid.toString().substring(0, 8) : name;
    }

    private String statisticDisplay(String statistic, long value) {
        if (statistic.equalsIgnoreCase("minecraft:play_time")) {
            return com.shotzok.settings.ScoreboardValueFormatter.playtime(value);
        }
        return String.valueOf(value);
    }

    private String format(double value) {
        if (Math.floor(value) == value) {
            return String.valueOf((long) value);
        }
        return String.format(java.util.Locale.US, "%.2f", value);
    }

    private String stripColorName(String input) {
        if (input == null) {
            return "";
        }
        return input
                .replaceAll("(?i)&#[0-9a-f]{6}", "")
                .replaceAll("(?i)&[0-9a-fk-or]", "");
    }

    private Optional<EconomyBridge> economy() {
        try {
            Class<?> apiClass = Class.forName(EXCELLENT_ECONOMY_API);
            org.bukkit.plugin.RegisteredServiceProvider<?> provider = plugin.getServer().getServicesManager().getRegistration(apiClass);
            return provider == null ? Optional.empty() : EconomyBridge.create(plugin, provider.getProvider(), apiClass);
        } catch (ClassNotFoundException exception) {
            return Optional.empty();
        }
    }

    private record EconomyBridge(org.bukkit.plugin.java.JavaPlugin plugin, Object api, Method hasCurrency, Method getBalanceAsync) {
        private static Optional<EconomyBridge> create(org.bukkit.plugin.java.JavaPlugin plugin, Object api, Class<?> apiClass) {
            try {
                return Optional.of(new EconomyBridge(
                        plugin,
                        api,
                        apiClass.getMethod("hasCurrency", String.class),
                        apiClass.getMethod("getBalanceAsync", UUID.class, String.class)));
            } catch (NoSuchMethodException exception) {
                plugin.getLogger().warning("ExcellentEconomy API changed: " + exception.getMessage());
                return Optional.empty();
            }
        }

        private boolean hasCurrency(String currency) {
            Object result = invoke(hasCurrency, currency).orElse(false);
            return result instanceof Boolean bool && bool;
        }

        private double balance(UUID uuid, String currency) {
            Object result = invoke(getBalanceAsync, uuid, currency).orElse(null);
            if (!(result instanceof CompletableFuture<?> future)) {
                return 0D;
            }
            try {
                Object value = future.get(1, TimeUnit.SECONDS);
                return value instanceof Number number ? number.doubleValue() : 0D;
            } catch (Exception exception) {
                return 0D;
            }
        }

        private Optional<Object> invoke(Method method, Object... args) {
            try {
                return Optional.ofNullable(method.invoke(api, args));
            } catch (IllegalAccessException | InvocationTargetException exception) {
                plugin.getLogger().warning("ExcellentEconomy call failed: " + exception.getMessage());
                return Optional.empty();
            }
        }
    }
}
