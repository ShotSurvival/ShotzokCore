package com.shotzok.core;

import com.shotzok.core.ui.EconomyUiNavigation;
import com.shotzok.core.ui.PlayerHeads;
import com.shotzok.core.text.ConfigText;
import com.shotzok.core.text.ConfiguredLore;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.presentation.MoneyPresentationService;
import com.shotzok.economy.sell.SellValueFormatter;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.model.user.User;
import net.luckperms.api.node.types.MetaNode;
import net.luckperms.api.node.types.PrefixNode;
import net.luckperms.api.node.types.SuffixNode;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.Server;
import org.bukkit.Statistic;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.plugin.RegisteredServiceProvider;

public final class ShotzokProfilePlugin implements Listener {
    private static final String EXCELLENT_ECONOMY_API = "su.nightexpress.excellenteconomy.api.ExcellentEconomyAPI";
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();

    private final ShotzokCorePlugin plugin;
    private final OwnerConfigLoader configLoader;
    // Players whose next inventory-close should NOT auto-return to the main menu,
    // because they clicked an explicit "back" button that already opened it.
    private YamlConfiguration config;

    public ShotzokProfilePlugin(ShotzokCorePlugin plugin) {
        this.plugin = plugin;
        this.configLoader = new OwnerConfigLoader(
                plugin,
                OwnerConfigProfile.PROFILE,
                (current, defaults) -> applyPhase8ProfileMigration(
                        current,
                        defaults,
                        message -> getLogger().warning(message)));
    }

    public void onDisable() {
        // Nothing to clean up yet; kept so ShotzokCorePlugin can disable every module uniformly.
    }

    /** Capture Bukkit metadata on the server thread; read offline statistics on the caller's IO executor. */
    public java.util.concurrent.CompletableFuture<Map<String, String>> publicSnapshot(UUID id, java.util.concurrent.Executor io) {
        OfflinePlayer target = getServer().getOfflinePlayer(id);
        if (target.getName() == null || !target.hasPlayedBefore() && !target.isOnline())
            return java.util.concurrent.CompletableFuture.failedFuture(new IllegalArgumentException("player-not-found"));
        var values = new java.util.HashMap<String, String>();
        values.put("player", target.getName());
        Player online = target.getPlayer();
        if (online != null) values.putAll(replacements(target));
        var statsFile = getServer().getWorlds().getFirst().getWorldFolder().toPath().resolve("stats").resolve(id + ".json");
        var stats = online != null ? java.util.concurrent.CompletableFuture.completedFuture(values)
                : java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                    try {
                        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
                        com.fasterxml.jackson.databind.JsonNode custom = mapper.createObjectNode();
                        if (java.nio.file.Files.isRegularFile(statsFile)) {
                            if (java.nio.file.Files.size(statsFile) > 4_194_304) throw new IOException("Oversized player stats");
                            custom = mapper.readTree(java.nio.file.Files.readAllBytes(statsFile)).path("stats").path("minecraft:custom");
                        }
                        long ticks = custom.path("minecraft:play_time").asLong(0);
                        values.put("playtime", com.shotzok.settings.ScoreboardValueFormatter.playtime(ticks));
                        values.put("deaths", custom.path("minecraft:deaths").asText("0"));
                        values.put("player_kills", custom.path("minecraft:player_kills").asText("0"));
                        values.put("mob_kills", custom.path("minecraft:mob_kills").asText("0"));
                        return values;
                    } catch (IOException failure) { throw new java.util.concurrent.CompletionException(failure); }
                }, io);
        var keys = keysSnapshot(id);
        var money = plugin.moneyPresentation().map(p -> p.refreshBalance(id))
                .orElseGet(() -> java.util.concurrent.CompletableFuture.completedFuture(Optional.empty()));
        var provider = getServer().getServicesManager().getRegistration(LuckPerms.class);
        java.util.concurrent.CompletableFuture<User> user = provider == null
                ? java.util.concurrent.CompletableFuture.completedFuture(null) : provider.getProvider().getUserManager().loadUser(id);
        int priority = cosmeticPriority();
        return java.util.concurrent.CompletableFuture.allOf(stats, keys, money, user).thenApply(ignored -> {
            Map<String, String> result = new java.util.HashMap<>(stats.join());
            result.put("keys", keys.join());
            result.put("money", money.join().map(value -> "$" + value.format()).orElse(""));
            User lp = user.join();
            result.put("rank", lp == null ? "" : lp.getPrimaryGroup());
            result.put("suffix", lp == null ? "" : lp.data().toCollection().stream().filter(SuffixNode.class::isInstance)
                    .map(SuffixNode.class::cast).filter(node -> node.getPriority() == priority).map(SuffixNode::getMetaValue).findFirst().orElse(""));
            result.replaceAll((key, value) -> ConfigText.plain(value));
            return Map.copyOf(result);
        });
    }

    private java.util.concurrent.CompletableFuture<String> keysSnapshot(UUID id) {
        try {
            Class<?> apiClass = Class.forName(EXCELLENT_ECONOMY_API);
            var provider = getServer().getServicesManager().getRegistration(apiClass);
            String currency = config.getString("keys.currency", "keys").toLowerCase(java.util.Locale.ROOT);
            if (provider == null || !Boolean.TRUE.equals(apiClass.getMethod("hasCurrency", String.class).invoke(provider.getProvider(), currency)))
                return java.util.concurrent.CompletableFuture.completedFuture("");
            Object result = apiClass.getMethod("getBalanceAsync", UUID.class, String.class).invoke(provider.getProvider(), id, currency);
            if (result instanceof java.util.concurrent.CompletableFuture<?> future)
                return future.thenApply(value -> value instanceof Number number ? formatNumber(number.doubleValue()) : "");
        } catch (ReflectiveOperationException ignored) { }
        return java.util.concurrent.CompletableFuture.completedFuture("");
    }

    public void onEnable() {
        initializeConfig();
        getServer().getPluginManager().registerEvents(this, plugin);
    }

    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
            if (!sender.hasPermission("shotzokcore.profile.reload")) {
                message(sender, "no-permission");
                return true;
            }
            if (!reloadConfigSafely()) {
                return true;
            }
            message(sender, "reloaded");
            return true;
        }
        if (!(sender instanceof Player viewer)) {
            message(sender, "player-only");
            return true;
        }
        if (!viewer.hasPermission("shotzokcore.profile.use")) {
            message(viewer, "no-permission");
            return true;
        }
        boolean returnToMenu = openedFromMenu(args);
        OfflinePlayer target = viewer;
        if (args.length > 0 && !args[0].startsWith("__")) {
            if (!viewer.hasPermission("shotzokcore.profile.others")) {
                message(viewer, "no-permission");
                return true;
            }
            target = target(args[0]).orElse(null);
            if (target == null) {
                message(viewer, "player-not-found");
                return true;
            }
        }
        open(viewer, target, returnToMenu);
        return true;
    }

    public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        if (args.length != 1) {
            return List.of();
        }
        String prefix = args[0].toLowerCase();
        if (sender.hasPermission("shotzokcore.profile.reload") && "reload".startsWith(prefix)) {
            return List.of("reload");
        }
        if (!sender.hasPermission("shotzokcore.profile.others")) {
            return List.of();
        }
        return getServer().getOnlinePlayers().stream()
                .map(Player::getName)
                .filter(name -> name.toLowerCase().startsWith(prefix))
                .toList();
    }

    private void open(Player viewer, OfflinePlayer target, boolean returnToMenu) {
        ProfileHolder holder = new ProfileHolder(
                returnToMenu, target.getUniqueId(), UUID.randomUUID());
        /*
         * Built once for the whole render. Every statistic read on an offline
         * target re-reads and re-parses that player's stats file, so rebuilding
         * this per item turned one menu open into dozens of disk reads on the
         * main thread.
         */
        Map<String, String> replacements = replacements(target);
        Inventory inventory = Bukkit.createInventory(
                holder,
                size(),
                render(config.getString(
                        "gui.title", "&8%player%'s Profile"),
                        replacements));
        holder.setInventory(inventory);
        inventory.setItem(config.getInt("gui.slots.head", 10), headItem(target, replacements));
        inventory.setItem(config.getInt("gui.slots.keys", 12), configuredItem("gui.items.keys", Material.TRIPWIRE_HOOK, replacements));
        inventory.setItem(config.getInt("gui.slots.playtime", 13), configuredItem("gui.items.playtime", Material.CLOCK, replacements));
        inventory.setItem(config.getInt("gui.slots.stats", 14), configuredItem("gui.items.stats", Material.IRON_SWORD, replacements));
        inventory.setItem(config.getInt("gui.slots.cosmetics", 15), configuredItem("gui.items.cosmetics", Material.NAME_TAG, replacements));
        MoneyPresentationService presentation =
                plugin.moneyPresentation().orElse(null);
        int moneySlot = moneySlot();
        if (moneySlot >= 0) {
            inventory.setItem(moneySlot, moneyItem(
                    replacements,
                    presentation == null
                            ? Optional.empty()
                            : presentation.cachedBalance(target.getUniqueId())));
        }
        if (returnToMenu) {
            inventory.setItem(config.getInt("gui.slots.back", 22), configuredItem("gui.items.back", Material.ARROW, replacements));
        }
        viewer.openInventory(inventory);
        if (presentation != null && moneySlot >= 0) {
            presentation.refreshBalance(target.getUniqueId()).whenComplete(
                    (balance, failure) -> {
                        try {
                            Bukkit.getScheduler().runTask(plugin, () -> {
                                if (!viewer.isOnline()
                                        || !(viewer.getOpenInventory().getTopInventory()
                                        .getHolder() instanceof ProfileHolder current)
                                        || !current.sessionId().equals(holder.sessionId())
                                        || !current.targetId().equals(target.getUniqueId())) {
                                    return;
                                }
                                viewer.getOpenInventory().getTopInventory().setItem(
                                        moneySlot,
                                        moneyItem(
                                                replacements,
                                                failure == null && balance != null
                                                        ? balance
                                                        : Optional.empty()));
                            });
                        } catch (org.bukkit.plugin.IllegalPluginAccessException ignored) {
                            // Plugin shutdown won the race with the async projection.
                        }
                    });
        }
    }

    private ItemStack moneyItem(
            Map<String, String> replacements,
            Optional<MoneyAmount> amount
    ) {
        String unavailable = config.getString(
                "format.money-unavailable", "&7Unavailable");
        String exact = amount
                .map(value -> "$" + value.format())
                .orElse(unavailable);
        String compact = amount
                .map(value -> SellValueFormatter.compact(value, "$"))
                .orElse(unavailable);
        ItemStack stack = new ItemStack(material(
                "gui.items.money.material", Material.SUNFLOWER));
        ItemMeta meta = stack.getItemMeta();
        Map<String, String> values = new java.util.HashMap<>(replacements);
        values.put("money", compact);
        values.put("money_exact", exact);
        values.put("money_compact", compact);
        meta.displayName(render(config.getString(
                "gui.items.money.name", "&aMoney"), values));
        meta.lore(ConfiguredLore.visibleLines(
                        config.getStringList("gui.items.money.lore")).stream()
                .map(line -> render(line, values))
                .toList());
        stack.setItemMeta(meta);
        return stack;
    }

    private int moneySlot() {
        int configured = config.getInt("gui.slots.money", 16);
        java.util.Set<Integer> occupied = new java.util.HashSet<>(java.util.List.of(
                config.getInt("gui.slots.head", 10),
                config.getInt("gui.slots.keys", 12),
                config.getInt("gui.slots.playtime", 13),
                config.getInt("gui.slots.stats", 14),
                config.getInt("gui.slots.cosmetics", 15),
                config.getInt("gui.slots.back", 22)));
        if (configured >= 0 && configured < size() && !occupied.contains(configured)) {
            return configured;
        }
        for (int slot = 0; slot < size(); slot++) {
            if (!occupied.contains(slot)) {
                getLogger().warning(
                        "Profile Money slot collides; using safe slot " + slot + ".");
                return slot;
            }
        }
        getLogger().severe(
                "Profile Money item is unavailable because no collision-free slot exists.");
        return -1;
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (!(event.getView().getTopInventory().getHolder() instanceof ProfileHolder holder)) {
            return;
        }
        event.setCancelled(true);
        if (holder.returnToMenu() && event.getRawSlot() == config.getInt("gui.slots.back", 22)) {
            // Plugin close first, so the Escape-return below never also fires.
            player.closeInventory();
            plugin.openMainMenu(player);
        }
    }

    /**
     * Escape returns to the main menu; the Back button, a profile refresh,
     * death and disconnect do not. See
     * {@link EconomyUiNavigation#returnAfterPlayerClose}.
     */
    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player player)
                || !(event.getView().getTopInventory().getHolder() instanceof ProfileHolder holder)
                || !holder.returnToMenu()) {
            return;
        }
        EconomyUiNavigation.returnAfterPlayerClose(plugin, event,
                () -> true, () -> true, () -> plugin.openMainMenu(player));
    }

    private ItemStack headItem(
            OfflinePlayer target,
            Map<String, String> replacements
    ) {
        ItemStack stack = new ItemStack(Material.PLAYER_HEAD);
        ItemMeta meta = stack.getItemMeta();
        if (meta instanceof SkullMeta skullMeta) {
            PlayerHeads.applyCachedSkin(skullMeta, target);
        }
        meta.displayName(render(
                config.getString("gui.items.head.name", "&e%player%"),
                replacements));
        meta.lore(ConfiguredLore.visibleLines(
                        config.getStringList("gui.items.head.lore")).stream()
                .map(line -> render(line, replacements))
                .toList());
        stack.setItemMeta(meta);
        return stack;
    }

    private ItemStack configuredItem(
            String path,
            Material fallback,
            Map<String, String> replacements
    ) {
        ItemStack stack = new ItemStack(material(path + ".material", fallback));
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(render(
                config.getString(path + ".name", "&eProfile"),
                replacements));
        meta.lore(ConfiguredLore.visibleLines(
                        config.getStringList(path + ".lore")).stream()
                .map(line -> render(line, replacements))
                .toList());
        stack.setItemMeta(meta);
        return stack;
    }

    /**
     * Every value for one profile render.
     *
     * <p>Build this once per menu: the statistic lookups below each re-read the
     * target's stats file from disk when they are offline.
     */
    private Map<String, String> replacements(OfflinePlayer target) {
        Player online = target.getPlayer();
        String nameColor = online == null ? "" : activeNameColor(online);
        String suffix = online == null ? "" : activeSuffix(online);
        String noCosmetic = config.getString("format.none", "&7None");
        return Map.ofEntries(
                Map.entry("player", target.getName() == null ? "Unknown" : target.getName()),
                Map.entry("display_name", online == null ? target.getName() == null ? "Unknown" : target.getName() : LEGACY.serialize(online.displayName())),
                Map.entry("keys", formatNumber(keysBalance(online))),
                Map.entry("playtime", playtime(target)),
                Map.entry("deaths", formatNumber(stat(target, Statistic.DEATHS))),
                Map.entry("mob_kills", formatNumber(stat(target, Statistic.MOB_KILLS))),
                Map.entry("player_kills", formatNumber(stat(target, Statistic.PLAYER_KILLS))),
                Map.entry("name_color", nameColor.isBlank() ? noCosmetic : nameColor + "Color"),
                Map.entry("suffix", suffix.isBlank() ? noCosmetic : suffix)
        );
    }


    private double keysBalance(Player player) {
        if (player == null) {
            return 0D;
        }
        return economy()
                .filter(api -> api.hasCurrency(config.getString("keys.currency", "keys")))
                .map(api -> api.balance(player, config.getString("keys.currency", "keys")))
                .orElse(0D);
    }

    private String activeNameColor(Player player) {
        User user = luckPermsUser(player).orElse(null);
        if (user == null) {
            return "";
        }
        String metaKey = nameColorMetaKey();
        String color = user.data().toCollection().stream()
                .filter(MetaNode.class::isInstance)
                .map(MetaNode.class::cast)
                .filter(node -> node.getMetaKey().equalsIgnoreCase(metaKey))
                .map(MetaNode::getMetaValue)
                .findFirst()
                .orElse("");
        if (!color.isEmpty()) {
            return color;
        }
        int priority = cosmeticPriority();
        return user.data().toCollection().stream()
                .filter(PrefixNode.class::isInstance)
                .map(PrefixNode.class::cast)
                .filter(node -> node.getPriority() == priority)
                .map(PrefixNode::getMetaValue)
                .findFirst()
                .orElse("");
    }

    private String activeSuffix(Player player) {
        User user = luckPermsUser(player).orElse(null);
        if (user == null) {
            return "";
        }
        int priority = cosmeticPriority();
        return user.data().toCollection().stream()
                .filter(SuffixNode.class::isInstance)
                .map(SuffixNode.class::cast)
                .filter(node -> node.getPriority() == priority)
                .map(SuffixNode::getMetaValue)
                .findFirst()
                .orElse("");
    }

    private Optional<User> luckPermsUser(Player player) {
        RegisteredServiceProvider<LuckPerms> provider = getServer().getServicesManager().getRegistration(LuckPerms.class);
        if (provider == null) {
            return Optional.empty();
        }
        User user = provider.getProvider().getUserManager().getUser(player.getUniqueId());
        return Optional.ofNullable(user);
    }

    private int cosmeticPriority() {
        File keyShopFile = new File(plugin.getDataFolder(), "keyshop.yml");
        if (keyShopFile.isFile()) {
            return YamlConfiguration.loadConfiguration(keyShopFile).getInt("luckperms.meta-priority", config.getInt("luckperms.cosmetic-priority", 90));
        }
        return config.getInt("luckperms.cosmetic-priority", 90);
    }

    private String nameColorMetaKey() {
        File keyShopFile = new File(plugin.getDataFolder(), "keyshop.yml");
        if (keyShopFile.isFile()) {
            return YamlConfiguration.loadConfiguration(keyShopFile).getString("luckperms.name-color-meta-key", "shotzok-name-color");
        }
        return config.getString("luckperms.name-color-meta-key", "shotzok-name-color");
    }

    private Optional<EconomyBridge> economy() {
        try {
            Class<?> apiClass = Class.forName(EXCELLENT_ECONOMY_API);
            RegisteredServiceProvider<?> provider = getServer().getServicesManager().getRegistration(apiClass);
            return provider == null ? Optional.empty() : EconomyBridge.create(plugin, provider.getProvider(), apiClass);
        } catch (ClassNotFoundException exception) {
            return Optional.empty();
        }
    }

    private String playtime(OfflinePlayer player) {
        return com.shotzok.settings.ScoreboardValueFormatter.playtime(stat(player, Statistic.PLAY_ONE_MINUTE));
    }

    private int stat(OfflinePlayer player, Statistic statistic) {
        try {
            return player.getStatistic(statistic);
        } catch (IllegalArgumentException exception) {
            return 0;
        }
    }

    /**
     * Resolves {@code /profile <name>} from Paper's user cache.
     *
     * <p>The previous full walk of {@code getOfflinePlayers()} built an
     * {@code OfflinePlayer} for every account the server had ever seen, on the
     * main thread, for a command any player can run. A cache miss is now a
     * "player not found" rather than a stall, and it never calls out to Mojang.
     */
    private Optional<OfflinePlayer> target(String name) {
        Player online = getServer().getPlayerExact(name);
        if (online != null) {
            return Optional.of(online);
        }
        return Optional.ofNullable(getServer().getOfflinePlayerIfCached(name));
    }

    private boolean openedFromMenu(String[] args) {
        for (String arg : args) {
            if (arg.equalsIgnoreCase("__menu")) {
                return true;
            }
        }
        return false;
    }

    private int size() {
        int size = config.getInt("gui.size", 27);
        return Math.max(9, Math.min(54, ((size + 8) / 9) * 9));
    }

    private Material material(String path, Material fallback) {
        Material material = Material.matchMaterial(config.getString(path, fallback.name()));
        return material == null ? fallback : material;
    }

    private Component render(
            String template,
            Map<String, String> replacements
    ) {
        Map<String, String> literal = new java.util.HashMap<>(replacements);
        Map<String, Component> components = new java.util.HashMap<>();
        for (String key : List.of("display_name", "name_color", "suffix")) {
            String configured = literal.remove(key);
            if (configured != null) {
                components.put(key, ConfigText.parse(configured));
            }
        }
        return ConfigText.item(
                template == null ? "" : template,
                literal,
                components);
    }

    private String formatNumber(double value) {
        if (Math.floor(value) == value) {
            return String.valueOf((long) value);
        }
        return String.format(java.util.Locale.US, "%.2f", value);
    }

    private void message(CommandSender sender, String key) {
        String raw = config.getString("messages." + key, key);
        if (raw == null || raw.isBlank()) {
            return;
        }
        sender.sendMessage(ConfigText.parse(
                config.getString("messages.prefix", "") + raw));
    }

    private void initializeConfig() {
        try {
            this.config = configLoader.loadInitialValidated(
                    PlayerInterfaceConfigValidation::profile);
            logConfigMutation();
        } catch (IOException exception) {
            getLogger().severe(
                    "Could not initialize profile.yml: "
                            + exception.getMessage());
            throw new IllegalStateException(
                    "Could not initialize profile.yml.",
                    exception);
        }
    }

    private boolean reloadConfigSafely() {
        OwnerConfigLoader.ReloadResult<YamlConfiguration> result =
                configLoader.reloadValidated(
                        PlayerInterfaceConfigValidation::profile);
        if (!result.accepted()) {
            return false;
        }
        this.config = result.value();
        logConfigMutation();
        return true;
    }

    private void logConfigMutation() {
        if (configLoader.lastLoadMutated()) {
            getLogger().info("Updated profile.yml with missing default options.");
        }
    }

    static boolean applyPhase8ProfileMigration(
            YamlConfiguration current,
            YamlConfiguration defaults,
            Consumer<String> warning
    ) {
        if (current.getInt("config-migrations.phase8", 0) >= 1) {
            return false;
        }
        boolean changed = false;
        if (!current.contains("gui.items.money")) {
            current.set("gui.items.money", defaults.get("gui.items.money"));
            changed = true;
        }
        if (!current.contains("format.money-unavailable")) {
            current.set("format.money-unavailable",
                    defaults.get("format.money-unavailable"));
            changed = true;
        }
        if (!current.contains("gui.slots.money")) {
            java.util.Set<Integer> used = new java.util.HashSet<>();
            ConfigurationSection slots =
                    current.getConfigurationSection("gui.slots");
            if (slots != null) {
                for (String key : slots.getKeys(false)) {
                    used.add(current.getInt("gui.slots." + key, -1));
                }
            }
            int preferred = defaults.getInt("gui.slots.money", 16);
            int selected = !used.contains(preferred) ? preferred : -1;
            if (selected < 0) {
                int menuSize = Math.max(9, Math.min(54,
                        ((current.getInt("gui.size", 27) + 8) / 9) * 9));
                for (int slot = 0; slot < menuSize; slot++) {
                    if (!used.contains(slot)) {
                        selected = slot;
                        break;
                    }
                }
            }
            if (selected >= 0) {
                current.set("gui.slots.money", selected);
                changed = true;
            } else {
                warning.accept(
                        "No collision-free Profile slot is available for Money.");
            }
        }
        current.set("config-migrations.phase8", 1);
        return true;
    }

    private Server getServer() {
        return plugin.getServer();
    }

    private Logger getLogger() {
        return plugin.getLogger();
    }


    private static final class ProfileHolder implements InventoryHolder {
        private final boolean returnToMenu;
        private final UUID targetId;
        private final UUID sessionId;
        private Inventory inventory;

        private ProfileHolder(boolean returnToMenu, UUID targetId, UUID sessionId) {
            this.returnToMenu = returnToMenu;
            this.targetId = targetId;
            this.sessionId = sessionId;
        }

        private boolean returnToMenu() {
            return returnToMenu;
        }

        private UUID targetId() {
            return targetId;
        }

        private UUID sessionId() {
            return sessionId;
        }

        private void setInventory(Inventory inventory) {
            this.inventory = inventory;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private record EconomyBridge(Object api, Method currencyById, Method getBalance) {
        private static Optional<EconomyBridge> create(ShotzokCorePlugin plugin, Object api, Class<?> apiClass) {
            try {
                return Optional.of(new EconomyBridge(api, apiClass.getMethod("currencyById", String.class), apiClass.getMethod("getBalance", Player.class, String.class)));
            } catch (NoSuchMethodException exception) {
                plugin.getLogger().warning("ExcellentEconomy API changed: " + exception.getMessage());
                return Optional.empty();
            }
        }

        private boolean hasCurrency(String currency) {
            try {
                return currencyById.invoke(api, currency) != null;
            } catch (IllegalAccessException | InvocationTargetException exception) {
                return false;
            }
        }

        private double balance(Player player, String currency) {
            try {
                Object value = getBalance.invoke(api, player, currency);
                return value instanceof Number number ? number.doubleValue() : 0D;
            } catch (IllegalAccessException | InvocationTargetException exception) {
                return 0D;
            }
        }
    }
}
