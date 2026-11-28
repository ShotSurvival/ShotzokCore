package com.shotzok.keyshop;

import com.shotzok.core.OwnerConfigLoader;
import com.shotzok.core.OwnerConfigProfile;
import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.message.ConfiguredMessage;
import com.shotzok.core.message.ConfiguredMessageAdapter;
import com.shotzok.core.message.ConfiguredMessageDispatcher;
import com.shotzok.core.message.MessageDelivery;
import com.shotzok.core.sound.ConfiguredSound;
import com.shotzok.core.sound.ConfiguredSoundAdapter;
import com.shotzok.core.text.ConfigText;
import com.shotzok.keyshop.provenance.KeyShopProvenanceService;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Server;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.scheduler.BukkitTask;

public final class ShotzokKeyShopPlugin implements TabCompleter {
    private static final String CONFIG_RESOURCE = "keyshop.yml";
    static final int LATEST_CONFIG_VERSION = 2;

    private final ShotzokCorePlugin plugin;
    private final OwnerConfigLoader configLoader;
    private YamlConfiguration rawConfig;
    private KeyShopConfig config;
    private Map<String, ConfiguredMessage> configuredMessages = Map.of();
    private Map<String, ConfiguredSound> configuredSounds = Map.of();
    private KeyShopService service;
    private KeyShopProvenanceService provenance;
    /** Whether this uptime has already tried to load or create the key. */
    private boolean provenanceAttempted;
    private KeyShopMenu menu;
    private KeyShopExpansion placeholderExpansion;
    private BukkitTask timedKeyRewardTask;
    private boolean timedKeyRewardManagedExternally;

    public ShotzokKeyShopPlugin(ShotzokCorePlugin plugin) {
        this.plugin = plugin;
        this.configLoader = new OwnerConfigLoader(
                plugin,
                OwnerConfigProfile.KEYSHOP,
                ShotzokKeyShopPlugin::migrate);
    }

    public void onEnable() {
        /*
         * An established provenance key is loaded before, and independently
         * of, keyshop.yml. Signed gear stays in circulation whether or not
         * today's shop file validates, and the one ExpiredGearReaper (plus Sell
         * and Auction verification) is built from provenance() right after this
         * returns. Loading the key only after a successful validation left the
         * reaper with no key for the whole uptime: timed gear never expired and
         * block budgets were never enforced.
         *
         * A key that was never established is still only created once the
         * shop config validates: with no key there is no signed gear to
         * police, and a broken first start must not mint secret material.
         */
        if (KeyShopProvenanceService.established(privateDirectory())) {
            loadProvenance();
        }
        try {
            publish(configLoader.loadInitialValidated(
                    ShotzokKeyShopPlugin::decode));
        } catch (IOException | RuntimeException exception) {
            getLogger().log(
                    Level.SEVERE,
                    "Keyshop is unavailable because keyshop.yml failed validation. "
                            + (provenanceAttempted
                                    ? "Timed-gear expiry and block budgets still run. "
                                    : "")
                            + "Fix the file and run /keyshop reload to bring the shop up.",
                    exception);
            return;
        }
        if (!provenanceAttempted) {
            loadProvenance();
        }
        activate();
    }

    private java.nio.file.Path privateDirectory() {
        return plugin.getDataFolder().toPath().resolve("data").resolve("private");
    }

    private void loadProvenance() {
        provenanceAttempted = true;
        try {
            this.provenance = KeyShopProvenanceService.loadOrCreate(privateDirectory());
        } catch (IOException exception) {
            this.provenance = null;
            getLogger().log(
                    java.util.logging.Level.SEVERE,
                    "Could not establish private Keyshop provenance key material. "
                            + "Direct Keyshop item issuance and the renamed-item sell exception are disabled.",
                    exception);
        }
    }

    /**
     * Builds the shop around a published, validated config. Runs once: at
     * startup, or on the first {@code /keyshop reload} that recovers from a
     * startup config that failed validation.
     */
    private void activate() {
        this.service = new KeyShopService(plugin, config, provenance);
        this.menu = new KeyShopMenu(this, config, service);
        getServer().getPluginManager().registerEvents(menu, plugin);
        if (getServer().getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            this.placeholderExpansion = new KeyShopExpansion(this, service);
            this.placeholderExpansion.register();
            getLogger().info("Registered ShotzokCore keyshop PlaceholderAPI placeholders.");
        }
        restartTimedKeyReward();
    }

    public void onDisable() {
        if (menu != null) menu.disable();
        cancelTimedKeyReward();
        if (placeholderExpansion != null) {
            placeholderExpansion.unregister();
        }
        if (provenance != null) {
            provenance.close();
            provenance = null;
        }
    }

    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
            // Checked before the "shop is up" guard below: reload is the one
            // command that must work while a failed startup config left the
            // shop down, because it is how the owner brings it back.
            reload(sender);
            return true;
        }
        if (config == null || service == null || menu == null) {
            return true;
        }
        if (args.length >= 1 && args[0].equalsIgnoreCase("admin")) {
            return adminCommand(sender, args);
        }
        if (!(sender instanceof Player player)) {
            message(sender, "player-only", Map.of());
            return true;
        }
        if (!player.hasPermission("shotzokcore.keyshop.use")) {
            message(player, "no-permission", Map.of());
            return true;
        }
        menu.openMain(player, openedFromMenu(args));
        return true;
    }

    /**
     * Validates and publishes keyshop.yml, reporting the outcome to the sender.
     *
     * <p>When the startup file failed validation there is no previous config
     * to keep, so a valid file here does the startup work that was skipped
     * and brings the shop up. A rejected file tells the sender why instead of
     * returning silently; the previous validated config, if any, stays active.
     */
    private void reload(CommandSender sender) {
        if (!sender.hasPermission("shotzokcore.keyshop.reload")) {
            messageOrDefault(sender, "no-permission",
                    "&cYou do not have permission", Map.of());
            return;
        }
        LoadedConfig loaded;
        try {
            // Same validate-then-publish path as reloadValidated, but the
            // rejection reason comes back to us so the sender can see it.
            loaded = configLoader.loadInitialValidated(
                    ShotzokKeyShopPlugin::decode);
        } catch (IOException | RuntimeException exception) {
            String reason = boundedReason(exception);
            getLogger().warning(config == null
                    ? "keyshop.yml reload rejected; Keyshop stays unavailable: " + reason
                    : "keyshop.yml reload rejected; the previous validated configuration "
                            + "remains active: " + reason);
            messageOrDefault(sender, "reload-failed",
                    DEFAULT_RELOAD_FAILED, Map.of("reason", reason));
            return;
        }
        publish(loaded);
        if (service == null || menu == null) {
            if (!provenanceAttempted) {
                /*
                 * No key was ever established, and the reaper, Sell and
                 * Auction were already built without one. Minting a key now
                 * would issue signed timed gear that nothing ever expires, so
                 * direct gear stays disabled until the next restart creates
                 * the key before those modules are built.
                 */
                getLogger().warning("Keyshop provenance key material was never established; "
                        + "direct Keyshop gear stays unavailable until the next restart.");
            }
            activate();
            getLogger().info("Keyshop is now available after /keyshop reload.");
        } else {
            service.setConfig(config);
            menu.setConfig(config);
            restartTimedKeyReward();
        }
        // The timed-gear countdown lives in packet projection, which reads
        // its format once when it is built. Without this, editing the
        // format and reloading changes nothing a player can see.
        plugin.refreshItemWorthProjection();
        message(sender, "reloaded", Map.of());
    }

    static final String DEFAULT_RELOAD_FAILED =
            "&cKeyshop reload rejected: %reason%";

    static String boundedReason(Throwable exception) {
        String message = exception.getMessage();
        if (message == null || message.isBlank()) {
            return exception.getClass().getSimpleName();
        }
        String singleLine = message.replace('\r', ' ').replace('\n', ' ').trim();
        return singleLine.length() <= 240
                ? singleLine
                : singleLine.substring(0, 237) + "...";
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        if (config == null || service == null) {
            if (args.length == 1 && sender.hasPermission("shotzokcore.keyshop.reload")) {
                return List.of("reload").stream().filter(value -> value.startsWith(args[0].toLowerCase())).toList();
            }
            return List.of();
        }
        if (args.length == 1 && sender.hasPermission("shotzokcore.keyshop.admin")) {
            return List.of("admin", "reload").stream().filter(value -> value.startsWith(args[0].toLowerCase())).toList();
        }
        if (args.length >= 2 && args[0].equalsIgnoreCase("admin")) {
            return adminTabComplete(sender, args);
        }
        if (args.length == 1 && sender.hasPermission("shotzokcore.keyshop.reload")) {
            return List.of("reload").stream().filter(value -> value.startsWith(args[0].toLowerCase())).toList();
        }
        return List.of();
    }

    public YamlConfiguration rawConfig() {
        return rawConfig;
    }

    static void migrate(
            YamlConfiguration current,
            YamlConfiguration defaults
    ) throws IOException {
        int version = current.isInt("config-version")
                ? current.getInt("config-version") : 1;
        if (version < 1 || version > LATEST_CONFIG_VERSION) {
            throw new IOException(
                    "Unsupported keyshop.yml config-version: " + version);
        }
        if (version < 2) {
            copyMissing(defaults, current, "timed-gear");
        }
        current.set("config-version", LATEST_CONFIG_VERSION);
    }

    private static void copyMissing(
            YamlConfiguration defaults,
            YamlConfiguration target,
            String root
    ) {
        ConfigurationSection section = defaults.getConfigurationSection(root);
        if (section == null) {
            return;
        }
        for (String child : section.getKeys(true)) {
            String path = root + "." + child;
            if (!defaults.isConfigurationSection(path) && !target.contains(path)) {
                target.set(path, defaults.get(path));
            }
        }
    }

    public Optional<KeyShopProvenanceService> provenance() {
        return Optional.ofNullable(provenance);
    }

    /** The typed view of the current file, for callers outside this package. */
    public Optional<KeyShopConfig> config() {
        return Optional.ofNullable(config);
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

    public void openMainMenu(Player player) {
        plugin.openMainMenu(player);
    }

    public void openFromShop(Player player) {
        if (config == null || service == null || menu == null) return;
        if (!player.hasPermission("shotzokcore.keyshop.use")) {
            message(player, "no-permission", Map.of());
            return;
        }
        menu.openMain(player, com.shotzok.core.ui.EconomyUiOrigin.SHOP_HUB);
    }

    /**
     * The configured Keys currency id ({@code keyshop.yml} {@code currency}),
     * the only id {@link #depositCurrency} accepts; empty while Keyshop is not
     * loaded.
     */
    public String currency() {
        return config == null ? "" : config.currency();
    }

    public boolean depositCurrency(Player player, String currency, double amount) {
        if (service == null || currency == null || currency.isBlank() || !currency.equalsIgnoreCase(config.currency())) {
            return false;
        }
        return service.deposit(player, amount);
    }

    public CompletableFuture<KeyDepositResult> depositCurrency(UUID account, String currency, double amount) {
        if (service == null || currency == null || currency.isBlank() || !currency.equalsIgnoreCase(config.currency())) {
            return CompletableFuture.completedFuture(KeyDepositResult.REJECTED);
        }
        return service.deposit(account, amount);
    }

    public void setTimedKeyRewardManagedExternally(boolean managedExternally) {
        this.timedKeyRewardManagedExternally = managedExternally;
        restartTimedKeyReward();
    }

    public boolean withdrawCurrency(Player player, String currency, double amount) {
        if (service == null || currency == null || currency.isBlank() || !currency.equalsIgnoreCase(config.currency())) {
            return false;
        }
        return service.withdraw(player, amount);
    }

    public double currencyBalance(Player player, String currency) {
        if (service == null || currency == null || currency.isBlank() || !currency.equalsIgnoreCase(config.currency())) {
            return 0D;
        }
        return service.balance(player);
    }

    public boolean currencyAvailable(String currency) {
        return service != null && currency != null && currency.equalsIgnoreCase(config.currency());
    }

    private boolean adminCommand(CommandSender sender, String[] args) {
        if (!sender.hasPermission("shotzokcore.keyshop.admin")) {
            message(sender, "no-permission", Map.of());
            return true;
        }
        if (args.length < 4) {
            message(sender, "admin-usage", Map.of());
            return true;
        }
        Player target = getServer().getPlayerExact(args[2]);
        if (target == null) {
            message(sender, "admin-player-not-found", Map.of("player", args[2]));
            return true;
        }
        KeyShopItem item = itemById(args[3]);
        if (item == null) {
            message(sender, "admin-item-not-found", Map.of("item", args[3]));
            return true;
        }
        switch (args[1].toLowerCase()) {
            case "grant", "give", "giveunlock" -> {
                if (!service.grantUnlock(target, item)) {
                    message(sender, "admin-cosmetic-only", Map.of("item", ConfigText.plain(item.name())));
                    return true;
                }
                message(sender, "admin-granted", Map.of("player", target.getName(), "item", ConfigText.plain(item.name())));
            }
            case "revoke", "remove", "removeunlock" -> {
                if (!service.revokeUnlock(target, item)) {
                    message(sender, "admin-cosmetic-only", Map.of("item", ConfigText.plain(item.name())));
                    return true;
                }
                message(sender, "admin-revoked", Map.of("player", target.getName(), "item", ConfigText.plain(item.name())));
            }
            case "equip" -> {
                if (!service.equipUnlock(target, item)) {
                    message(sender, "admin-equip-failed", Map.of("player", target.getName(), "item", ConfigText.plain(item.name())));
                    return true;
                }
                message(sender, "admin-equipped", Map.of("player", target.getName(), "item", ConfigText.plain(item.name())));
            }
            case "unequip", "reset" -> {
                if (!service.reset(target, item.category())) {
                    message(sender, "admin-equip-failed", Map.of("player", target.getName(), "item", ConfigText.plain(item.name())));
                    return true;
                }
                message(sender, "admin-unequipped", Map.of("player", target.getName(), "item", ConfigText.plain(item.name())));
            }
            default -> message(sender, "admin-usage", Map.of());
        }
        return true;
    }

    private List<String> adminTabComplete(CommandSender sender, String[] args) {
        if (!sender.hasPermission("shotzokcore.keyshop.admin")) {
            return List.of();
        }
        if (args.length == 2) {
            return filter(List.of("grant", "revoke", "equip", "unequip"), args[1]);
        }
        if (args.length == 3) {
            return filter(getServer().getOnlinePlayers().stream().map(Player::getName).toList(), args[2]);
        }
        if (args.length == 4) {
            return filter(items().stream().map(KeyShopItem::id).toList(), args[3]);
        }
        return List.of();
    }

    private KeyShopItem itemById(String id) {
        return items().stream()
                .filter(item -> item.id().equalsIgnoreCase(id))
                .findFirst()
                .orElse(null);
    }

    private List<KeyShopItem> items() {
        return java.util.stream.Stream.of(config.colors(), config.suffixes(), config.gear())
                .flatMap(List::stream)
                .toList();
    }

    private List<String> filter(List<String> values, String prefix) {
        String lower = prefix == null ? "" : prefix.toLowerCase();
        return values.stream().filter(value -> value.toLowerCase().startsWith(lower)).toList();
    }

    /**
     * Sends {@code messages.<key>} when the owner configured it, otherwise the
     * code-level default. Also safe while no keyshop.yml has ever validated,
     * which is exactly when reload feedback is needed most.
     */
    void messageOrDefault(
            CommandSender sender,
            String key,
            String fallback,
            Map<String, String> replacements
    ) {
        if (rawConfig != null && configuredMessages.containsKey(key)) {
            message(sender, key, replacements);
            return;
        }
        String prefix = rawConfig == null ? "" : rawConfig.getString("messages.prefix", "");
        ConfiguredMessage message = new ConfiguredMessage(fallback, MessageDelivery.CHAT);
        if (message.sendsPacket()) {
            ConfiguredMessageDispatcher.send(sender, message.prefixed(prefix), replacements);
        }
    }

    public void message(CommandSender sender, String key, Map<String, String> replacements) {
        String prefix = rawConfig.getString("messages.prefix", "");
        ConfiguredMessage message = configuredMessages.getOrDefault(
                key,
                new ConfiguredMessage(key, MessageDelivery.CHAT));
        if (!message.sendsPacket()) {
            return;
        }
        ConfiguredMessageDispatcher.send(
                sender,
                message.prefixed(prefix),
                replacements);
    }

    /**
     * Tells a player that a piece of timed gear just expired.
     *
     * <p>Silent when the owner has removed {@code messages.gear-expired}:
     * {@link #message} would otherwise fall back to sending the key name
     * itself, and "gear-expired" in chat is worse than saying nothing.
     *
     * <p>{@code %item%} is the item's display name as plain text, so it takes
     * the colour of the surrounding message instead of pasting raw formatting
     * codes into chat.
     */
    public void notifyGearExpired(
            Player player,
            ItemStack expired,
            com.shotzok.keyshop.expiry.ExpiredGearNotifier.Reason reason
    ) {
        if (player == null || expired == null || rawConfig == null) {
            return;
        }
        String key = reason == com.shotzok.keyshop.expiry.ExpiredGearNotifier.Reason.BLOCKS
                ? "gear-worn-out"
                : "gear-expired";
        if (!rawConfig.contains("messages." + key)) {
            return;
        }
        message(player, key, Map.of("item", expiredItemName(expired)));
    }

    private static String expiredItemName(ItemStack expired) {
        try {
            ItemMeta meta = expired.getItemMeta();
            if (meta != null && meta.hasDisplayName() && meta.displayName() != null) {
                return PlainTextComponentSerializer.plainText()
                        .serialize(meta.displayName());
            }
        } catch (RuntimeException | LinkageError exception) {
            // Falls through to the material, which is always readable.
        }
        return expired.getType().name().toLowerCase(java.util.Locale.ROOT)
                .replace('_', ' ');
    }

    void play(Player player, String path) {
        ConfiguredSound sound = configuredSounds.get(path);
        if (sound != null) {
            sound.play(player);
        }
    }

    private boolean openedFromMenu(String[] args) {
        for (String arg : args) {
            if (arg.equalsIgnoreCase("__menu")) {
                return true;
            }
        }
        return false;
    }

    private void publish(LoadedConfig loaded) {
        this.rawConfig = loaded.raw();
        this.config = loaded.typed();
        this.configuredMessages = loaded.messages();
        this.configuredSounds = loaded.sounds();
    }

    private void restartTimedKeyReward() {
        cancelTimedKeyReward();
        if (config == null || service == null || timedKeyRewardManagedExternally
                || !config.timedKeyRewardEnabled()
                || config.timedKeyRewardAmount() <= 0D) {
            return;
        }
        long intervalTicks = config.timedKeyRewardIntervalSeconds() * 20L;
        this.timedKeyRewardTask = getServer().getScheduler().runTaskTimer(plugin, this::runTimedKeyReward, intervalTicks, intervalTicks);
    }

    private void cancelTimedKeyReward() {
        if (timedKeyRewardTask != null) {
            timedKeyRewardTask.cancel();
            timedKeyRewardTask = null;
        }
    }

    private void runTimedKeyReward() {
        String permission = config.timedKeyRewardPermission();
        double amount = config.timedKeyRewardAmount();
        for (Player player : getServer().getOnlinePlayers()) {
            if (!permission.isBlank() && !player.hasPermission(permission)) {
                continue;
            }
            service.deposit(player, amount);
        }
    }

    static void validateConfig(YamlConfiguration candidate)
            throws IOException {
        Object currency = candidate.get("currency");
        if (!(currency instanceof String value) || value.isBlank()) {
            throw new IOException("keyshop.yml currency must be nonblank text.");
        }
        for (String root : List.of("colors", "suffixes", "gear")) {
            if (!candidate.contains(root)) {
                continue;
            }
            ConfigurationSection catalogue =
                    candidate.getConfigurationSection(root);
            if (catalogue == null) {
                throw new IOException(
                        "keyshop.yml catalogue must be a section: " + root);
            }
            for (String id : catalogue.getKeys(false)) {
                String path = root + "." + id;
                if (!candidate.isConfigurationSection(path)) {
                    throw new IOException(
                            "keyshop.yml product must be a section: " + path);
                }
                Object price = candidate.get(path + ".price");
                if (!(price instanceof Number number)
                        || !Double.isFinite(number.doubleValue())
                        || number.doubleValue() < 0D) {
                    throw new IOException(
                            "keyshop.yml product price is invalid: " + path);
                }
                String materialName = candidate.getString(path + ".material");
                org.bukkit.Material material = org.bukkit.Material.matchMaterial(
                        materialName == null ? "" : materialName);
                if (material == null || material.isAir() || !material.isItem()) {
                    throw new IOException(
                            "keyshop.yml product material is invalid: " + path);
                }
                validateVanillaStacking(candidate, path, root, material);
            }
        }
        decodeMessages(candidate);
        decodeSounds(candidate);
        validateGui(candidate);
        validateLore(candidate);
    }

    private static void validateVanillaStacking(
            YamlConfiguration candidate,
            String path,
            String catalogue,
            org.bukkit.Material material
    ) throws IOException {
        String option = path + ".stack-with-vanilla";
        if (!candidate.contains(option)) {
            return;
        }
        if (!candidate.isBoolean(option)) {
            throw new IOException(
                    "keyshop.yml stack-with-vanilla must be boolean: " + path);
        }
        if (!candidate.getBoolean(option)) {
            return;
        }
        boolean safe = catalogue.equals("gear")
                && KeyShopConfig.stackableMaterial(
                        material, candidate.getInt(path + ".amount", 1))
                && candidate.getStringList(path + ".commands").isEmpty()
                && candidate.getStringList(path + ".item-lore").isEmpty()
                && !candidate.getBoolean(path + ".hide-enchantments", false)
                && candidate.getInt(path + ".expires-after-hours", 0) == 0
                && candidate.getInt(path + ".expires-after-blocks", 0) == 0
                && !candidate.contains(path + ".trim");
        ConfigurationSection enchantments = candidate.getConfigurationSection(
                path + ".enchantments");
        safe &= enchantments == null || enchantments.getKeys(false).isEmpty();
        if (!safe) {
            throw new IOException(
                    "keyshop.yml stack-with-vanilla is only valid for plain stackable gear: "
                            + path);
        }
    }

    private static LoadedConfig decode(YamlConfiguration candidate)
            throws IOException {
        validateConfig(candidate);
        return new LoadedConfig(
                candidate,
                new KeyShopConfig(candidate),
                decodeMessages(candidate),
                decodeSounds(candidate));
    }

    private static Map<String, ConfiguredMessage> decodeMessages(
            YamlConfiguration candidate
    ) throws IOException {
        Object prefix = candidate.get("messages.prefix");
        if (prefix != null && !(prefix instanceof String)) {
            throw new IOException("keyshop.yml messages.prefix must be text.");
        }
        Map<String, ConfiguredMessage> messages = new LinkedHashMap<>();
        for (String key : List.of(
                "no-permission", "player-only", "reloaded", "equipped",
                "unequipped", "unavailable", "not-enough",
                "economy-unavailable", "luckperms-unavailable", "purchased",
                "admin-usage", "admin-player-not-found", "admin-item-not-found",
                "admin-cosmetic-only", "admin-equip-failed", "admin-granted",
                "admin-revoked", "admin-equipped", "admin-unequipped",
                "inventory-full", "delivery-failed", "gear-expired",
                "gear-worn-out", "reload-failed")) {
            String path = "messages." + key;
            if (candidate.contains(path)) {
                messages.put(key, ConfiguredMessageAdapter.read(
                        candidate, path, MessageDelivery.CHAT));
            }
        }
        return Map.copyOf(messages);
    }

    private static Map<String, ConfiguredSound> decodeSounds(
            YamlConfiguration candidate
    ) throws IOException {
        Map<String, ConfiguredSound> sounds = new LinkedHashMap<>();
        for (String key : List.of(
                "open", "click", "buy", "equip", "unequip", "failed", "preview")) {
            String path = "sounds." + key;
            if (candidate.contains(path)) {
                sounds.put(path, ConfiguredSoundAdapter.read(candidate, path));
            } else {
                sounds.put(path, fallbackSound(1.0D));
            }
        }
        return Map.copyOf(sounds);
    }

    private static ConfiguredSound fallbackSound(double volume)
            throws IOException {
        YamlConfiguration fallback = new YamlConfiguration();
        fallback.set("sound.enabled", true);
        fallback.set("sound.sound", "UI_BUTTON_CLICK");
        fallback.set("sound.volume", volume);
        fallback.set("sound.pitch", 1.0D);
        return ConfiguredSoundAdapter.read(fallback, "sound");
    }

    private static void validateGui(YamlConfiguration candidate)
            throws IOException {
        validateMenu(candidate, "main-menu", 27, List.of(
                "balance-slot", "colors-slot", "featured-slot", "suffixes-slot",
                "back-slot", "gear-slot"));
        validateMenu(candidate, "category-menu", 54, List.of(
                "balance-slot", "back-slot"));
        validateMenu(candidate, "confirm", 27, List.of(
                "item-slot", "confirm-slot", "cancel-slot"));
        for (String path : List.of(
                "balance-item.material", "back-item.material",
                "main-menu.filler.material", "main-menu.colors-item.material",
                "main-menu.featured-item.material", "main-menu.suffixes-item.material",
                "main-menu.gear-item.material", "category-menu.filler.material",
                "category-menu.back-item.material", "confirm.filler.material",
                "confirm.confirm-item.material", "confirm.cancel-item.material")) {
            if (!candidate.contains(path)) {
                continue;
            }
            String materialName = candidate.getString(path);
            org.bukkit.Material material = org.bukkit.Material.matchMaterial(
                    materialName == null ? "" : materialName);
            if (material == null || material.isAir() || !material.isItem()) {
                throw new IOException("keyshop.yml GUI material is invalid: " + path);
            }
        }
    }

    private static void validateLore(YamlConfiguration candidate)
            throws IOException {
        for (String path : candidate.getKeys(true)) {
            if (!path.endsWith(".lore")
                    || candidate.isConfigurationSection(path)) {
                continue;
            }
            Object raw = candidate.get(path);
            if (!(raw instanceof List<?> lore)) {
                throw new IOException("keyshop.yml GUI lore must be a list: " + path);
            }
            if (lore.stream().anyMatch(line -> line != null && !(line instanceof String))) {
                throw new IOException("keyshop.yml GUI lore entries must be text: " + path);
            }
        }
    }

    private static void validateMenu(
            YamlConfiguration candidate,
            String root,
            int fallbackSize,
            List<String> slots
    ) throws IOException {
        int size = fallbackSize;
        if (candidate.contains(root + ".size")) {
            if (!candidate.isInt(root + ".size")) {
                throw new IOException("keyshop.yml GUI size must be an integer: " + root);
            }
            size = candidate.getInt(root + ".size");
            if (size < 9 || size > 54 || size % 9 != 0) {
                throw new IOException("keyshop.yml GUI size is invalid: " + root);
            }
        }
        for (String slot : slots) {
            String path = root + "." + slot;
            if (!candidate.contains(path)) {
                continue;
            }
            if (!candidate.isInt(path)) {
                throw new IOException("keyshop.yml GUI slot must be an integer: " + path);
            }
            int value = candidate.getInt(path);
            if (value < 0 || value >= size) {
                throw new IOException("keyshop.yml GUI slot is outside its inventory: " + path);
            }
        }
    }

    private record LoadedConfig(
            YamlConfiguration raw,
            KeyShopConfig typed,
            Map<String, ConfiguredMessage> messages,
            Map<String, ConfiguredSound> sounds
    ) {
    }
}
