package com.shotzok.settings;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.player.KnownPlayerRegistry;
import com.shotzok.settings.api.ShotzokSettingsApi;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;
import org.bukkit.Server;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

public final class ShotzokSettingsPlugin implements ShotzokSettingsApi {
    private static final String CONFIG_RESOURCE = "settings.yml";
    private static final Map<String, String> DEFAULT_MESSAGES = Map.ofEntries(
            Map.entry("ignore-usage", "&cUsage: /ignore <player>"),
            Map.entry("unignore-usage", "&cUsage: /unignore <player>"),
            Map.entry("ignore-player-not-found",
                    "&cThat player is not known to this server"),
            Map.entry("ignore-player-ambiguous",
                    "&cThat name matches multiple known accounts"),
            Map.entry("ignore-self", "&cYou cannot ignore yourself"),
            Map.entry("ignored", "&aYou now ignore %player%"),
            Map.entry("unignored", "&aYou no longer ignore %player%"),
            Map.entry("already-ignored", "&eYou already ignore %player%"),
            Map.entry("not-ignored", "&eYou are not ignoring %player%"),
            Map.entry("night-vision-enabled", "&aNight Vision enabled."),
            Map.entry("night-vision-disabled", "&cNight Vision disabled."),
            Map.entry("ignore-save-failed",
                    "&cYour ignore list could not be saved; its previous value remains active"));

    private final ShotzokCorePlugin plugin;
    private final File configFile;
    private final File dataFolder;
    private SettingsConfigLoader configLoader;
    private YamlConfiguration config;
    private SettingsService settingsService;
    private SettingsController settingsController;
    private SettingsDialog settingsDialog;
    private SettingsChestMenu settingsChestMenu;
    private MainMenuService mainMenuService;
    private MainMenuDialog mainMenuDialog;
    private MainMenuChestMenu mainMenuChestMenu;
    private ClientSupport clientSupport;
    private KnownPlayerRegistry knownPlayers;

    public ShotzokSettingsPlugin(ShotzokCorePlugin plugin) {
        this.plugin = plugin;
        this.configFile = new File(plugin.getDataFolder(), CONFIG_RESOURCE);
        this.dataFolder = new File(new File(plugin.getDataFolder(), "data"), "settings");
    }

    public void onDisable() {
        if (settingsDialog != null) {
            settingsDialog.invalidateAll();
        }
        if (settingsService != null) {
            settingsService.shutdown();
        }
    }

    public void onEnable() {
        initializeConfig();
        migrateLegacyData();
        this.settingsService = new SettingsService(this);
        this.settingsService.load();
        this.knownPlayers = new KnownPlayerRegistry(getServer());
        this.knownPlayers.load();
        this.settingsController = new SettingsController(this, settingsService);
        this.settingsDialog = new SettingsDialog(this, settingsController);
        this.settingsChestMenu = new SettingsChestMenu(this, settingsController);
        this.mainMenuService = new MainMenuService(this);
        this.mainMenuDialog = new MainMenuDialog(this, mainMenuService);
        this.mainMenuChestMenu = new MainMenuChestMenu(this, mainMenuService);
        this.clientSupport = new ClientSupport(this);
        warnOnUnrecognisedBedrockPrefixes();

        getServer().getPluginManager().registerEvents(new SettingsListener(this, settingsService, settingsController), plugin);
        getServer().getPluginManager().registerEvents(settingsChestMenu, plugin);
        getServer().getPluginManager().registerEvents(mainMenuChestMenu, plugin);
        getServer().getScheduler().runTask(plugin, () -> getServer().getOnlinePlayers()
                .forEach(player -> SettingsEffects.apply(player, settingsService.get(player))));
    }

    @Override
    public boolean advancementFeedbackEnabled(UUID uuid) {
        return settingsService == null || settingsService.advancementFeedbackEnabled(uuid);
    }

    @Override
    public boolean challengeAutoClaimEnabled(UUID uuid) {
        return settingsService != null && settingsService.challengeAutoClaimEnabled(uuid);
    }

    @Override
    public boolean challengeAutoClaimAvailable(Player player) {
        return settingAvailable(player, SettingsKeys.CHALLENGE_AUTO_CLAIM);
    }

    @Override
    public boolean passiveKeyNotificationsEnabled(Player player) {
        return settingsService != null
                && settingAvailable(player, SettingsKeys.PASSIVE_KEY_NOTIFICATIONS)
                && settingsService.passiveKeyNotificationsEnabled(player.getUniqueId());
    }

    @Override
    public boolean tpaAutoAcceptEnabled(UUID uuid) {
        return settingsService != null && settingsService.tpaAutoAcceptEnabled(uuid);
    }

    @Override
    public boolean tpaChatMessagesEnabled(UUID uuid) {
        return settingsService == null || settingsService.tpaChatMessagesEnabled(uuid);
    }

    @Override
    public boolean outgoingTpaConfirmationEnabled(UUID uuid) {
        return settingsService == null || settingsService.outgoingTpaConfirmationEnabled(uuid);
    }

    @Override
    public boolean incomingTpaConfirmationEnabled(UUID uuid) {
        return settingsService == null || settingsService.incomingTpaConfirmationEnabled(uuid);
    }

    @Override
    public boolean receiveTpaRequests(UUID uuid) {
        return settingsService == null || settingsService.receiveTpaRequests(uuid);
    }

    @Override
    public boolean receiveTpaHereRequests(UUID uuid) {
        return settingsService == null || settingsService.receiveTpaHereRequests(uuid);
    }

    public boolean receivePayments(UUID uuid) {
        return settingsService == null || settingsService.receivePayments(uuid);
    }

    public boolean auctionPurchaseConfirmation(UUID uuid) {
        return settingsService == null
                || settingsService.auctionPurchaseConfirmation(uuid);
    }

    public boolean auctionSounds(UUID uuid) {
        return settingsService == null || settingsService.auctionSounds(uuid);
    }

    public boolean sellCashPayout(UUID uuid) {
        return settingsService != null && settingsService.get(uuid).sellCashPayout();
    }

    public boolean auctionSoldNotifications(UUID uuid) {
        return settingsService == null
                || settingsService.auctionSoldNotifications(uuid);
    }

    public boolean paymentChatMessages(UUID uuid) {
        return settingsService == null || settingsService.paymentChatMessages(uuid);
    }

    public boolean isIgnoring(UUID owner, UUID actor) {
        return settingsService != null && settingsService.isIgnoring(owner, actor);
    }

    void rememberPlayer(Player player) {
        if (knownPlayers != null) {
            knownPlayers.remember(player.getUniqueId(), player.getName());
        }
    }

    public CompletableFuture<Boolean> setReceivePayments(UUID uuid, boolean accepting) {
        if (settingsService == null) {
            return CompletableFuture.completedFuture(false);
        }
        return settingsService.setReceivePayments(uuid, accepting);
    }

    private boolean settingAvailable(Player player, String key) {
        if (!getConfig().getBoolean("settings." + key + ".enabled", true)) {
            return false;
        }
        String permission = getConfig().getString("settings." + key + ".permission", "");
        return permission == null || permission.isBlank() || player.hasPermission(permission);
    }

    boolean vanishBlocksMobSpawning(Player player) {
        return plugin.vanishBlocksMobSpawning(player);
    }

    /** False when the Vanish module is disabled or absent. */
    boolean isVanished(Player player) {
        return plugin.isVanished(player);
    }

    /** False when the Events module is disabled or absent. */
    boolean inManagedEventWorld(Player player) {
        org.bukkit.World world = player == null ? null : player.getWorld();
        return world != null && plugin.isEventWorld(world.getName());
    }

    public void resetPlayerData(UUID uuid) {
        settingsService.reset(uuid);
    }

    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (command.getName().equalsIgnoreCase("nightvision")) {
            return toggleNightVision(sender);
        }
        if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
            if (!sender.hasPermission("shotzoksettings.reload")) {
                message(sender, "no-permission");
                return true;
            }
            if (!reloadConfigSafely()) {
                return true;
            }
            if (settingsDialog != null) {
                settingsDialog.invalidateAll();
            }
            settingsService.load();
            getServer().getOnlinePlayers().forEach(player -> SettingsEffects.apply(player, settingsService.get(player)));
            message(sender, "reloaded");
            return true;
        }

        if (!(sender instanceof Player player)) {
            return true;
        }

        if (command.getName().equalsIgnoreCase("ignore")
                || command.getName().equalsIgnoreCase("unignore")) {
            return ignoreCommand(player, command.getName(), args);
        }

        if (command.getName().equalsIgnoreCase("menu")) {
            if (!player.hasPermission("shotzoksettings.menu")) {
                message(player, "no-permission");
                return true;
            }
            openMainMenu(player);
            return true;
        }

        if (!player.hasPermission("shotzoksettings.use")) {
            message(player, "no-permission");
            return true;
        }
        openSettings(player, openedFromMenu(args));
        return true;
    }

    private boolean toggleNightVision(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            return true;
        }
        if (!player.hasPermission("shotzoksettings.use")) {
            message(player, "no-permission");
            return true;
        }
        if (!settingsController.unlocked(player, SettingsKeys.NIGHT_VISION)) {
            settingsController.toggle(player, SettingsKeys.NIGHT_VISION, false);
            return true;
        }
        boolean enabled = settingsController.toggle(
                player, SettingsKeys.NIGHT_VISION, false);
        message(
                player,
                enabled ? "night-vision-enabled" : "night-vision-disabled",
                Map.of());
        return true;
    }

    public YamlConfiguration getConfig() {
        return config;
    }

    public List<String> onTabComplete(
            CommandSender sender,
            String commandName,
            String[] args
    ) {
        if (!(sender instanceof Player player) || args.length != 1
                || knownPlayers == null) {
            return List.of();
        }
        if (commandName.equalsIgnoreCase("ignore")) {
            return knownPlayers.onlineSuggestions(args[0]).stream()
                    .filter(name -> !name.equalsIgnoreCase(player.getName()))
                    .toList();
        }
        if (commandName.equalsIgnoreCase("unignore")) {
            Set<UUID> ignored = settingsService.ignoredPlayers(player.getUniqueId());
            return knownPlayers.knownSuggestions(args[0], 100).stream()
                    .filter(name -> {
                        KnownPlayerRegistry.Resolution resolution = knownPlayers.resolve(name);
                        return resolution.status() == KnownPlayerRegistry.Status.EXACT
                                && ignored.contains(resolution.identity().uuid());
                    })
                    .toList();
        }
        return List.of();
    }

    private boolean ignoreCommand(Player player, String commandName, String[] args) {
        if (!player.hasPermission("shotzokcore.ignore.use")) {
            message(player, "no-permission");
            return true;
        }
        boolean ignoring = commandName.equalsIgnoreCase("ignore");
        if (args.length != 1) {
            message(player, ignoring ? "ignore-usage" : "unignore-usage");
            return true;
        }
        KnownPlayerRegistry.Resolution resolution = knownPlayers.resolve(args[0]);
        if (resolution.status() != KnownPlayerRegistry.Status.EXACT) {
            message(player, resolution.status() == KnownPlayerRegistry.Status.AMBIGUOUS
                    ? "ignore-player-ambiguous" : "ignore-player-not-found");
            return true;
        }
        KnownPlayerRegistry.Identity target = resolution.identity();
        if (target.uuid().equals(player.getUniqueId())) {
            message(player, "ignore-self");
            return true;
        }
        boolean alreadyIgnoring = settingsService.isIgnoring(
                player.getUniqueId(), target.uuid());
        if (alreadyIgnoring == ignoring) {
            message(player, ignoring ? "already-ignored" : "not-ignored",
                    Map.of("player", target.name()));
            return true;
        }
        settingsService.setIgnoring(player.getUniqueId(), target.uuid(), ignoring)
                .whenComplete((saved, failure) -> mainThread(() -> {
                            if (failure != null || !Boolean.TRUE.equals(saved)) {
                                message(player, "ignore-save-failed");
                                return;
                            }
                            message(player, ignoring ? "ignored" : "unignored",
                                    Map.of("player", target.name()));
                        }));
        return true;
    }

    private void mainThread(Runnable action) {
        if (!plugin.isEnabled()) {
            return;
        }
        if (Bukkit.isPrimaryThread()) {
            action.run();
            return;
        }
        try {
            getServer().getScheduler().runTask(plugin, action);
        } catch (RuntimeException exception) {
            if (plugin.isEnabled()) {
                getLogger().warning(
                        "Could not marshal ignore-list feedback to the main thread: "
                                + exception.getMessage());
            }
        }
    }

    public File getDataFolder() {
        return dataFolder;
    }

    public Server getServer() {
        return plugin.getServer();
    }

    public Logger getLogger() {
        return plugin.getLogger();
    }

    public ShotzokCorePlugin bukkitPlugin() {
        return plugin;
    }

    private void openSettings(Player player, boolean returnToMenu) {
        if (!getConfig().getBoolean("fallback-gui.enabled", true) || clientSupport.shouldUseDialog(player)) {
            try {
                settingsDialog.open(player, returnToMenu);
                return;
            } catch (RuntimeException exception) {
                getLogger().warning("Could not open dialog settings for " + player.getName() + ", using fallback GUI: " + exception.getMessage());
            }
        }
        settingsChestMenu.open(player, returnToMenu);
    }

    public void openMainMenu(Player player) {
        if (!getConfig().getBoolean("main-menu.enabled", true)) {
            return;
        }
        if (!getConfig().getBoolean("fallback-gui.enabled", true) || clientSupport.shouldUseDialog(player)) {
            try {
                mainMenuDialog.open(player);
                return;
            } catch (RuntimeException exception) {
                getLogger().warning("Could not open dialog menu for " + player.getName() + ", using fallback GUI: " + exception.getMessage());
            }
        }
        mainMenuChestMenu.open(player);
    }

    public boolean isBedrock(Player player) {
        return clientSupport != null && clientSupport.isBedrock(player);
    }

    /**
     * Warns when a configured Bedrock name prefix produces names that the
     * player-name validator would reject.
     *
     * <p>Two settings have to agree for Bedrock players to work: this list,
     * which decides who is offered a chest menu instead of a dialog, and the
     * name pattern in {@link com.shotzok.core.PlayerNames}, which decides
     * whether {@code /pay} and the Auction House will accept the name at all.
     * They disagreed once already and nothing said so - Bedrock players simply
     * could not be paid and showed up as "Unknown seller". Changing the prefix
     * here without widening the pattern would silently bring that back, so it
     * is reported at startup instead.
     */
    private void warnOnUnrecognisedBedrockPrefixes() {
        for (String prefix : getConfig().getStringList("client-support.bedrock-name-prefixes")) {
            if (prefix == null || prefix.isBlank()) {
                continue;
            }
            if (!com.shotzok.core.PlayerNames.valid(prefix + "name")) {
                getLogger().warning(
                        "settings.yml client-support.bedrock-name-prefixes contains '"
                                + prefix + "', which the player-name validator does not"
                                + " accept. Players using that prefix will be offered the"
                                + " chest menu correctly, but /pay, /bal and the Auction"
                                + " House seller name will not recognise them.");
            }
        }
    }

    public boolean shouldUseDialog(Player player) {
        return clientSupport != null && clientSupport.shouldUseDialog(player);
    }

    void invalidateDialog(UUID playerId) {
        if (settingsDialog != null) {
            settingsDialog.invalidate(playerId);
        }
    }

    public ClientSupport clientSupport() {
        return clientSupport;
    }

    public String scoreboardLine(Player player, String key, String value) {
        if (settingsService == null || player == null || !SettingsKeys.ordered().contains(key)) {
            return "";
        }
        PlayerSettings settings = settingsService.cached(player.getUniqueId())
                .orElse(null);
        if (settings == null) {
            return "";
        }
        if (!settings.scoreboard() || !SettingsKeys.value(settings, key)) {
            return "";
        }
        return getConfig().getString("settings." + key + ".line", "%value%")
                .replace("%value%", value == null ? "" : value);
    }

    private boolean openedFromMenu(String[] args) {
        return args.length == 1 && args[0].equalsIgnoreCase("__menu");
    }

    public void message(CommandSender sender, String key) {
        message(sender, key, Map.of());
    }

    public void message(CommandSender sender, String key, Map<String, String> replacements) {
        String prefix = getConfig().getString("messages.prefix", "&8[&6Settings&8] ");
        String message = getConfig().getString(
                "messages." + key, defaultMessage(key));
        if (message == null || message.isBlank()) {
            return;
        }
        String rendered = prefix + message;
        for (Map.Entry<String, String> entry : replacements.entrySet()) {
            rendered = rendered.replace("%" + entry.getKey() + "%", entry.getValue());
        }
        sender.sendMessage(Text.legacy(rendered));
    }

    static String defaultMessage(String key) {
        return DEFAULT_MESSAGES.getOrDefault(key, "");
    }

    private void initializeConfig() {
        Path pluginFolder = plugin.getDataFolder().toPath();
        this.configLoader = new SettingsConfigLoader(
                configFile.toPath(),
                pluginFolder.resolve("backups").resolve("configs"),
                () -> {
                    try (InputStream input = plugin.getResource(CONFIG_RESOURCE)) {
                        if (input == null) {
                            throw new IOException(
                                    "Bundled settings.yml is unavailable.");
                        }
                        return input.readAllBytes();
                    }
                },
                getLogger()::warning);
        try {
            this.config = configLoader.loadInitial(Path.of(
                    "plugins",
                    "ShotzokSettings",
                    "config.yml"));
            logAppliedCategoryMigration();
        } catch (IOException exception) {
            getLogger().severe(
                    "Settings configuration validation failed; the Settings "
                            + "module cannot start: "
                            + exception.getMessage());
            throw new IllegalStateException(
                    "Settings configuration could not be validated.",
                    exception);
        }
    }

    private boolean reloadConfigSafely() {
        if (!configLoader.reload()) {
            return false;
        }
        this.config = configLoader.active();
        logAppliedCategoryMigration();
        return true;
    }

    private void logAppliedCategoryMigration() {
        configLoader.lastMigration().ifPresent(migration ->
                getLogger().info(
                        "Applied reviewed Settings category migration "
                                + migration + "."));
    }

    private void migrateLegacyData() {
        if (!dataFolder.exists() && !dataFolder.mkdirs()) {
            getLogger().warning("Could not create settings data folder.");
        }
        File target = new File(dataFolder, "data.yml");
        if (target.exists()) {
            return;
        }
        File legacyData = new File("plugins/ShotzokSettings/data.yml");
        if (legacyData.isFile()) {
            copyFile(legacyData, target);
            getLogger().info("Migrated settings player data from ShotzokSettings.");
        }
    }

    static boolean applyCombatScoreboardMigration(
            YamlConfiguration current,
            YamlConfiguration defaults
    ) {
        boolean changed = false;
        for (String key : List.of(
                SettingsKeys.SCOREBOARD_KILLS,
                SettingsKeys.SCOREBOARD_DEATHS)) {
            for (String path : List.of(
                    "defaults." + key,
                    "settings." + key + ".label",
                    "settings." + key + ".line")) {
                if (!current.contains(path) && defaults.contains(path)) {
                    current.set(path, defaults.get(path));
                    changed = true;
                }
            }
        }

        String path = "settings-categories.scoreboard.settings";
        List<String> entries = new ArrayList<>(current.getStringList(path));
        changed |= insertAfter(entries, SettingsKeys.SCOREBOARD_KILLS,
                SettingsKeys.SCOREBOARD_MONEY);
        changed |= insertAfter(entries, SettingsKeys.SCOREBOARD_DEATHS,
                SettingsKeys.SCOREBOARD_KILLS);
        if (changed) {
            current.set(path, entries);
        }
        return changed;
    }

    private static boolean insertAfter(
            List<String> values,
            String value,
            String after
    ) {
        if (values.stream().anyMatch(value::equalsIgnoreCase)) {
            return false;
        }
        for (int index = 0; index < values.size(); index++) {
            if (values.get(index).equalsIgnoreCase(after)) {
                values.add(index + 1, value);
                return true;
            }
        }
        values.add(value);
        return true;
    }

    static boolean applyAuctionSettingsMigration(
            YamlConfiguration current,
            YamlConfiguration defaults
    ) {
        boolean changed = false;
        for (String path : List.of(
                "settings." + SettingsKeys.AUCTION_PURCHASE_CONFIRMATION,
                "settings." + SettingsKeys.AUCTION_SOUNDS,
                "settings." + SettingsKeys.AUCTION_SOLD_NOTIFICATIONS)) {
            if (!current.contains(path) && defaults.contains(path)) {
                current.set(path, defaults.get(path));
                changed = true;
            }
        }

        String economyPath = "settings-categories.economy";
        if (!current.isConfigurationSection(economyPath)
                && defaults.isConfigurationSection(economyPath)) {
            current.set(economyPath, defaults.get(economyPath));
            changed = true;
        }
        if (current.getStringList(economyPath + ".lore")
                .equals(List.of("&7Payment privacy."))) {
            current.set(
                    economyPath + ".lore",
                    defaults.getStringList(economyPath + ".lore"));
            changed = true;
        }

        List<String> auctionKeys = List.of(
                SettingsKeys.AUCTION_PURCHASE_CONFIRMATION,
                SettingsKeys.AUCTION_SOUNDS,
                SettingsKeys.AUCTION_SOLD_NOTIFICATIONS);
        List<String> movedOwnerSettings = new ArrayList<>();
        ConfigurationSection categories =
                current.getConfigurationSection("settings-categories");
        if (categories != null) {
            for (String category : List.copyOf(categories.getKeys(false))) {
                if (category.equals("economy")) {
                    continue;
                }
                String settingsPath = "settings-categories." + category + ".settings";
                List<String> existing = new ArrayList<>(
                        current.getStringList(settingsPath));
                if (category.equals("auction-house")) {
                    for (String key : existing) {
                        if (!auctionKeys.contains(key)
                                && !movedOwnerSettings.contains(key)) {
                            movedOwnerSettings.add(key);
                        }
                    }
                }
                List<String> filtered = existing.stream()
                        .filter(key -> !auctionKeys.contains(key))
                        .toList();
                if (!filtered.equals(existing)) {
                    current.set(settingsPath, filtered);
                    changed = true;
                }
            }
        }

        List<String> economySettings = new ArrayList<>(
                current.getStringList(economyPath + ".settings"));
        for (String key : auctionKeys) {
            if (!economySettings.contains(key)) {
                economySettings.add(key);
                changed = true;
            }
        }
        for (String key : movedOwnerSettings) {
            if (!economySettings.contains(key)) {
                economySettings.add(key);
                changed = true;
            }
        }
        current.set(economyPath + ".settings", economySettings);

        if (current.contains("settings-categories.auction-house")) {
            current.set("settings-categories.auction-house", null);
            changed = true;
        }

        List<Integer> previousGeneratedSlots =
                List.of(10, 11, 12, 13, 14, 15, 16, 19);
        if (current.getIntegerList("fallback-gui.category-slots")
                .equals(previousGeneratedSlots)) {
            current.set(
                    "fallback-gui.category-slots",
                    defaults.getIntegerList("fallback-gui.category-slots"));
            changed = true;
        }
        return changed;
    }

    static boolean applyEconomyUiMigration(
            YamlConfiguration current,
            YamlConfiguration defaults,
            java.util.function.Consumer<String> warning
    ) {
        boolean changed = false;
        List<String> generatedPhase8Order = List.of(
                SettingsKeys.SCOREBOARD,
                SettingsKeys.SCOREBOARD_MONEY,
                SettingsKeys.SCOREBOARD_KEYS,
                SettingsKeys.SCOREBOARD_REBIRTH,
                SettingsKeys.SCOREBOARD_LEVEL,
                SettingsKeys.SCOREBOARD_PLAYTIME,
                SettingsKeys.SCOREBOARD_PING);
        if (current.getStringList("settings-categories.scoreboard.settings")
                .equals(generatedPhase8Order)) {
            current.set(
                    "settings-categories.scoreboard.settings",
                    defaults.getStringList(
                            "settings-categories.scoreboard.settings"));
            changed = true;
        }
        changed |= addMainMenuButton(current, defaults, "auction", warning);
        changed |= addMainMenuButton(current, defaults, "sell", warning);
        return changed;
    }

    static boolean addMainMenuButton(
            YamlConfiguration current,
            YamlConfiguration defaults,
            String key,
            java.util.function.Consumer<String> warning
    ) {
        String path = "main-menu.buttons." + key;
        if (current.contains(path)) {
            return false;
        }
        ConfigurationSection source = defaults.getConfigurationSection(path);
        if (source == null) {
            warning.accept("Cannot add the " + key + " main-menu button: bundled defaults are missing.");
            return false;
        }
        int size = Math.max(
                9,
                Math.min(
                        54,
                        ((current.getInt("main-menu.fallback-gui.size", 36) + 8) / 9) * 9));
        Set<Integer> occupied = new HashSet<>();
        ConfigurationSection buttons = current.getConfigurationSection("main-menu.buttons");
        if (buttons != null) {
            for (String existing : buttons.getKeys(false)) {
                int slot = current.getInt(
                        "main-menu.buttons." + existing + ".slot", -1);
                if (slot >= 0 && slot < size) {
                    occupied.add(slot);
                }
            }
        }
        int preferred = defaults.getInt(path + ".slot", -1);
        int selected = preferred >= 0 && preferred < size && !occupied.contains(preferred)
                ? preferred
                : java.util.stream.IntStream.range(0, size)
                .filter(slot -> !occupied.contains(slot))
                .findFirst()
                .orElse(-1);
        if (selected < 0) {
            warning.accept("Cannot add the " + key
                    + " main-menu button: no safe unused slot is available.");
            return false;
        }
        for (String child : source.getKeys(true)) {
            String sourcePath = path + "." + child;
            if (!source.isConfigurationSection(child)) {
                current.set(sourcePath, defaults.get(sourcePath));
            }
        }
        current.set(path + ".slot", selected);
        if (selected != preferred) {
            warning.accept("Added the " + key + " main-menu button at safe free slot "
                    + selected + " because configured slot " + preferred + " was occupied.");
        }
        return true;
    }

    static boolean removeArchivedQuestConfig(YamlConfiguration current) {
        boolean changed = false;
        for (String path : List.of("defaults.quest-auto-claim", "settings.quest-auto-claim")) {
            if (current.contains(path)) {
                current.set(path, null);
                changed = true;
            }
        }
        changed |= removeStringListValues(
                current,
                "settings-categories.general.settings",
                List.of("quest-auto-claim"));

        ConfigurationSection buttons = current.getConfigurationSection("main-menu.buttons");
        if (buttons == null) {
            return changed;
        }
        for (String key : List.copyOf(buttons.getKeys(false))) {
            String path = "main-menu.buttons." + key;
            if (MainMenuService.isArchivedQuestCommand(current.getString(path + ".command", ""))) {
                current.set(path, null);
                changed = true;
            }
        }
        return changed;
    }

    private static boolean removeStringListValues(YamlConfiguration config, String path, List<String> removed) {
        List<String> values = new ArrayList<>(config.getStringList(path));
        boolean changed = values.removeIf(value -> removed.stream().anyMatch(value::equalsIgnoreCase));
        if (changed) {
            config.set(path, values);
        }
        return changed;
    }

    static boolean migrateLegacyCategoryColors(YamlConfiguration current) {
        if (current.contains("dialog.inactive-category-format")) {
            return false;
        }
        boolean changed = false;
        if ("&7%label%:".equals(current.getString("dialog.category-format"))) {
            current.set("dialog.category-format", "&f%label%:");
            changed = true;
        }
        if ("&e%label%:".equals(current.getString("dialog.expanded-category-format"))) {
            current.set("dialog.expanded-category-format", "&a%label%:");
            changed = true;
        }
        return changed;
    }

    private void copyFile(File source, File target) {
        try {
            File parent = target.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                getLogger().warning("Could not create folder for " + target.getPath() + ".");
                return;
            }
            Files.copy(source.toPath(), target.toPath(), StandardCopyOption.COPY_ATTRIBUTES);
        } catch (IOException exception) {
            getLogger().warning("Could not migrate " + source.getPath() + ": " + exception.getMessage());
        }
    }
}
