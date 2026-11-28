package com.shotzok.ranks;

import com.shotzok.core.OwnerConfigLoader;
import com.shotzok.core.OwnerConfigProfile;
import com.shotzok.core.PlayerInterfaceConfigValidation;
import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.text.ConfigText;
import com.shotzok.core.text.ConfiguredLore;
import com.shotzok.ranks.RanksMenuHolder.BackTarget;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.context.ImmutableContextSet;
import net.luckperms.api.model.group.Group;
import net.luckperms.api.model.user.User;
import net.luckperms.api.node.NodeType;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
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
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.RegisteredServiceProvider;

public final class ShotzokRanksPlugin implements Listener {
    static final String PERK_MIGRATION_MARKER =
            "config-migrations.ranks-survival-plus-perks";
    static final String LAYOUT_MIGRATION_MARKER =
            "config-migrations.ranks-centered-layout";
    private static final int MIGRATION_VERSION = 1;
    static final List<String> LEGACY_SURVIVAL_PLUS_LORE = List.of(
            "&7Perks:",
            "&f- &e2 extra home slots &7(5 total)",
            "&f- &e1 key every minute &7while online",
            "&f- &eInstant spawn teleport",
            "&7  Spawn cooldown: &f30s &7to &a10s",
            "&f- &eInstant home teleport",
            "&7  Home cooldown: &f30s &7to &a5s",
            "&f- &ePriority queue &7when needed",
            "&f- &eCustom nametag and color",
            "&7  to stand out",
            "&f- &eChallenge auto claim",
            "&f- &eQuest auto claim",
            "&f- &eShorter TPA request cooldown");
    private final ShotzokCorePlugin plugin;
    private final OwnerConfigLoader configLoader;
    private final Set<UUID> suppressCloseReturn = new HashSet<>();
    private YamlConfiguration config;

    public ShotzokRanksPlugin(ShotzokCorePlugin plugin) {
        this.plugin = plugin;
        this.configLoader = new OwnerConfigLoader(
                plugin,
                OwnerConfigProfile.RANKS,
                ShotzokRanksPlugin::migrateConfig);
    }

    public void onEnable() {
        initializeConfig();
        Bukkit.getPluginManager().registerEvents(this, plugin);
    }

    public void onDisable() {
        // No state to clean up.
    }

    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (command.getName().equalsIgnoreCase("checkrank")) {
            return checkRank(sender, args);
        }
        if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
            if (!sender.hasPermission("shotzokcore.ranks.reload")) {
                message(sender, "no-permission");
                return true;
            }
            if (!reloadConfigSafely()) {
                return true;
            }
            message(sender, "reloaded");
            return true;
        }
        if (!sender.hasPermission("shotzokcore.ranks.use")) {
            message(sender, "no-permission");
            return true;
        }
        boolean creatorCommand = command.getName().equalsIgnoreCase("creator");
        if (creatorCommand && !sender.hasPermission("shotzokcore.creator.use")) {
            message(sender, "no-permission");
            return true;
        }
        if (!(sender instanceof Player player)) {
            message(sender, "player-only");
            return true;
        }
        boolean returnToMenu = openedFromMenu(args);
        if (creatorCommand) {
            openCreatorMenu(player, returnToMenu ? BackTarget.MENU : BackTarget.NONE, false);
        } else {
            openMenu(player, returnToMenu ? BackTarget.MENU : BackTarget.NONE);
        }
        return true;
    }

    private boolean checkRank(CommandSender sender, String[] args) {
        String permission = config.getString(
                "check-rank.permission", "shotzokcore.ranks.check");
        if (!permission.isBlank() && !sender.hasPermission(permission)) {
            message(sender, "no-permission");
            return true;
        }
        if (!(sender instanceof Player player)) {
            message(sender, "check-rank-player-only");
            return true;
        }
        if (args.length != 0) {
            message(player, "check-rank-usage");
            return true;
        }
        LuckPerms luckPerms = luckPerms().orElse(null);
        if (luckPerms == null) {
            message(player, "check-rank-unavailable");
            return true;
        }
        User user = luckPerms.getUserManager().getUser(player.getUniqueId());
        if (user == null) {
            message(player, "check-rank-unavailable");
            return true;
        }

        Instant now = Instant.now();
        ImmutableContextSet currentContexts = luckPerms.getContextManager()
                .getContext(player);
        List<RankStatusResolver.Membership> memberships = user
                .getNodes(NodeType.INHERITANCE).stream()
                .map(node -> new RankStatusResolver.Membership(
                        node.getGroupName(),
                        node.hasExpiry() ? node.getExpiry() : null,
                        node.getValue() && node.getContexts()
                                .isSatisfiedBy(currentContexts)))
                .toList();
        Set<String> ignored = new HashSet<>(config.getStringList(
                "check-rank.ignored-groups"));
        if (ignored.isEmpty()) {
            ignored.add("default");
        }
        Optional<RankStatusResolver.RankStatus> resolved =
                RankStatusResolver.resolve(
                        user.getPrimaryGroup(),
                        memberships,
                        ignored,
                        group -> groupWeight(luckPerms, group),
                        now);
        if (resolved.isEmpty()) {
            message(player, "check-rank-none");
            return true;
        }

        RankStatusResolver.RankStatus rank = resolved.orElseThrow();
        String displayName = rankDisplayName(luckPerms, rank.groupName());
        if (!rank.temporary()) {
            message(player, "check-rank-permanent", Map.of(
                    "rank", displayName));
            return true;
        }
        Duration remaining = Duration.between(now, rank.expiry());
        message(player, "check-rank-temporary", Map.of(
                "rank", displayName,
                "time", RankTimeFormatter.format(
                        remaining, rankTimeFormat())));
        return true;
    }

    public List<String> onTabComplete(CommandSender sender, String[] args) {
        if (args.length == 1
                && sender.hasPermission("shotzokcore.ranks.reload")
                && "reload".startsWith(args[0].toLowerCase(Locale.ROOT))) {
            return List.of("reload");
        }
        return List.of();
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof RanksMenuHolder holder)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        int slot = event.getRawSlot();
        if (slot < 0 || slot >= event.getView().getTopInventory().getSize()) {
            return;
        }
        String root = holder.screen() == RanksMenuHolder.Screen.CREATOR ? "creator-menu" : "menu";
        if (slot == config.getInt(root + ".close.slot", 22)) {
            player.closeInventory();
            return;
        }
        if (holder.screen() == RanksMenuHolder.Screen.RANKS) {
            ConfigurationSection ranks = config.getConfigurationSection("menu.ranks");
            if (ranks == null) {
                return;
            }
            for (String id : ranks.getKeys(false)) {
                String path = "menu.ranks." + id;
                if (config.getBoolean(path + ".enabled", true) && slot == config.getInt(path + ".slot", -1)) {
                    String configuredCommand = cleanCommand(config.getString(path + ".command", ""));
                    if (!configuredCommand.isBlank()) {
                        suppressCloseReturn.add(player.getUniqueId());
                        if (configuredCommand.equalsIgnoreCase("creator")) {
                            openCreatorMenu(player, BackTarget.RANKS, holder.backTarget() == BackTarget.MENU);
                            return;
                        }
                        player.closeInventory();
                        player.performCommand(configuredCommand);
                    }
                    return;
                }
            }
        }
    }

    @EventHandler
    public void onQuit(org.bukkit.event.player.PlayerQuitEvent event) {
        suppressCloseReturn.remove(event.getPlayer().getUniqueId());
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player player)) {
            return;
        }
        if (!(event.getView().getTopInventory().getHolder() instanceof RanksMenuHolder holder)) {
            return;
        }
        // Consumed on every Ranks close, including screens with no back target;
        // otherwise the flag outlives its click and swallows a later, unrelated
        // back navigation.
        if (suppressCloseReturn.remove(player.getUniqueId())
                || holder.backTarget() == BackTarget.NONE) {
            return;
        }
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!player.isOnline()) {
                return;
            }
            if (holder.backTarget() == BackTarget.MENU) {
                plugin.openMainMenu(player);
            } else if (holder.backTarget() == BackTarget.RANKS) {
                openMenu(player, holder.ranksReturnToMenu() ? BackTarget.MENU : BackTarget.NONE);
            }
        });
    }

    private void openMenu(Player player, BackTarget backTarget) {
        RanksMenuHolder holder = new RanksMenuHolder(RanksMenuHolder.Screen.RANKS, backTarget, false);
        Inventory inventory = Bukkit.createInventory(holder, menuSize(), legacy(config.getString("menu.title", "&8Server Ranks")));
        holder.setInventory(inventory);
        fill(inventory);
        ConfigurationSection ranks = config.getConfigurationSection("menu.ranks");
        if (ranks != null) {
            for (String id : ranks.getKeys(false)) {
                setItem(inventory, "menu.ranks." + id);
            }
        }
        setItem(inventory, "menu.close");
        player.openInventory(inventory);
    }

    private void openCreatorMenu(Player player, BackTarget backTarget, boolean ranksReturnToMenu) {
        RanksMenuHolder holder = new RanksMenuHolder(RanksMenuHolder.Screen.CREATOR, backTarget, ranksReturnToMenu);
        Inventory inventory = Bukkit.createInventory(holder, menuSize("creator-menu.size"), legacy(config.getString("creator-menu.title", "&8Creator Rank")));
        holder.setInventory(inventory);
        fill(inventory, "creator-menu.filler");
        ConfigurationSection items = config.getConfigurationSection("creator-menu.items");
        if (items != null) {
            for (String id : items.getKeys(false)) {
                setItem(inventory, "creator-menu.items." + id);
            }
        }
        setItem(inventory, "creator-menu.close");
        player.openInventory(inventory);
    }

    private void fill(Inventory inventory) {
        fill(inventory, "menu.filler");
    }

    private void fill(Inventory inventory, String path) {
        if (!config.getBoolean(path + ".enabled", false)) {
            return;
        }
        ItemStack filler = item(path);
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            inventory.setItem(slot, filler);
        }
    }

    private void setItem(Inventory inventory, String path) {
        if (!config.getBoolean(path + ".enabled", true)) {
            return;
        }
        int slot = config.getInt(path + ".slot", -1);
        if (slot >= 0 && slot < inventory.getSize()) {
            inventory.setItem(slot, item(path));
        }
    }

    private ItemStack item(String path) {
        Material material = Material.matchMaterial(config.getString(path + ".material", "NETHER_STAR"));
        ItemStack stack = new ItemStack(material == null ? Material.NETHER_STAR : material);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(legacy(config.getString(path + ".name", " ")));
        List<Component> lore = ConfiguredLore.visibleLines(
                        config.getStringList(path + ".lore")).stream()
                .map(this::legacy)
                .toList();
        if (!lore.isEmpty()) {
            meta.lore(lore);
        }
        stack.setItemMeta(meta);
        return stack;
    }

    private int menuSize() {
        return menuSize("menu.size");
    }

    private int menuSize(String path) {
        int requested = config.getInt(path, 27);
        return Math.max(9, Math.min(54, ((requested + 8) / 9) * 9));
    }

    private String cleanCommand(String input) {
        String command = input == null ? "" : input.trim();
        while (command.startsWith("/")) {
            command = command.substring(1);
        }
        return command;
    }

    private boolean openedFromMenu(String[] args) {
        for (String arg : args) {
            if (arg.equalsIgnoreCase("__menu")) {
                return true;
            }
        }
        return false;
    }

    private void message(CommandSender sender, String key) {
        message(sender, key, Map.of());
    }

    private void message(
            CommandSender sender,
            String key,
            Map<String, String> replacements
    ) {
        String raw = config.getString(
                "messages." + key,
                defaultMessage(key));
        if (raw != null && !raw.isBlank()) {
            sender.sendMessage(ConfigText.parse(
                    config.getString("messages.prefix", "") + raw,
                    replacements));
        }
    }

    private static String defaultMessage(String key) {
        return switch (key) {
            case "check-rank-player-only" ->
                    "&cOnly players can use /checkrank";
            case "check-rank-usage" -> "&cUsage: /checkrank";
            case "check-rank-unavailable" ->
                    "&cYour rank could not be checked right now";
            case "check-rank-none" ->
                    "&7You do not currently have a timed or permanent rank";
            case "check-rank-permanent" ->
                    "&aYour rank is &f%rank%&a and does not expire";
            case "check-rank-temporary" ->
                    "&aYour &f%rank% &arank expires in &f%time%";
            default -> key;
        };
    }

    private Optional<LuckPerms> luckPerms() {
        RegisteredServiceProvider<LuckPerms> provider =
                plugin.getServer().getServicesManager().getRegistration(
                        LuckPerms.class);
        return provider == null
                ? Optional.empty()
                : Optional.of(provider.getProvider());
    }

    private static int groupWeight(LuckPerms luckPerms, String groupName) {
        Group group = luckPerms.getGroupManager().getGroup(groupName);
        return group == null ? Integer.MIN_VALUE : group.getWeight().orElse(0);
    }

    private String rankDisplayName(LuckPerms luckPerms, String groupName) {
        String configured = config.getString(
                "check-rank.display-names."
                        + groupName.toLowerCase(Locale.ROOT), "");
        if (!configured.isBlank()) {
            return configured;
        }
        Group group = luckPerms.getGroupManager().getGroup(groupName);
        if (group != null && group.getDisplayName() != null
                && !group.getDisplayName().isBlank()) {
            return group.getDisplayName();
        }
        String[] words = groupName.replace('_', '-').split("-");
        List<String> readable = java.util.Arrays.stream(words)
                .filter(word -> !word.isBlank())
                .map(word -> Character.toUpperCase(word.charAt(0))
                        + word.substring(1).toLowerCase(Locale.ROOT))
                .toList();
        return readable.isEmpty() ? groupName : String.join(" ", readable);
    }

    private RankTimeFormatter.Format rankTimeFormat() {
        return new RankTimeFormatter.Format(
                config.getInt("check-rank.time-format.maximum-parts", 2),
                config.getString("check-rank.time-format.separator", " "),
                config.getString("check-rank.time-format.days", "%value%d"),
                config.getString("check-rank.time-format.hours", "%value%h"),
                config.getString("check-rank.time-format.minutes", "%value%m"),
                config.getString("check-rank.time-format.seconds", "%value%s"));
    }

    private Component legacy(String input) {
        return ConfigText.item(input == null ? "" : input, java.util.Map.of());
    }

    private void initializeConfig() {
        try {
            this.config = configLoader.loadInitialValidated(
                    PlayerInterfaceConfigValidation::ranks);
            logConfigMutation();
        } catch (IOException exception) {
            getLogger().severe(
                    "Could not initialize ranks.yml: "
                            + exception.getMessage());
            throw new IllegalStateException(
                    "Could not initialize ranks.yml.",
                    exception);
        }
    }

    private boolean reloadConfigSafely() {
        OwnerConfigLoader.ReloadResult<YamlConfiguration> result =
                configLoader.reloadValidated(
                        PlayerInterfaceConfigValidation::ranks);
        if (!result.accepted()) {
            return false;
        }
        this.config = result.value();
        logConfigMutation();
        return true;
    }

    private void logConfigMutation() {
        if (configLoader.lastLoadMutated()) {
            getLogger().info(
                    "Updated ranks.yml with reviewed config migrations or missing defaults.");
        }
    }

    static void migrateConfig(
            YamlConfiguration current,
            YamlConfiguration defaults
    ) throws IOException {
        migrateOldRankLayout(current);
        migrateSurvivalPlusPerks(current, defaults);
    }

    static boolean migrateOldRankLayout(YamlConfiguration config)
            throws IOException {
        if (migrationVersion(config, LAYOUT_MIGRATION_MARKER)
                >= MIGRATION_VERSION) {
            return false;
        }
        String survivalPath = "menu.ranks.survival-plus.slot";
        String creatorPath = "menu.ranks.creator.slot";
        if (config.getInt(survivalPath, -1) != 13 || config.getInt(creatorPath, -1) != 15) {
            return false;
        }
        config.set(survivalPath, 12);
        config.set(creatorPath, 14);
        config.set(LAYOUT_MIGRATION_MARKER, MIGRATION_VERSION);
        return true;
    }

    static boolean migrateSurvivalPlusPerks(
            YamlConfiguration current,
            YamlConfiguration defaults
    ) throws IOException {
        if (migrationVersion(current, PERK_MIGRATION_MARKER)
                >= MIGRATION_VERSION) {
            return false;
        }
        String path = "menu.ranks.survival-plus.lore";
        Object raw = current.get(path);
        if (!(raw instanceof List<?> values)
                || values.stream().anyMatch(value -> !(value instanceof String))) {
            return false;
        }
        List<String> lore = values.stream().map(String.class::cast).toList();
        if (!lore.equals(LEGACY_SURVIVAL_PLUS_LORE)) {
            return false;
        }
        List<String> replacement = defaults.getStringList(path);
        if (replacement.isEmpty()) {
            throw new IOException(
                    "Bundled ranks.yml is missing the reviewed perk lore.");
        }
        current.set(path, replacement);
        current.set(PERK_MIGRATION_MARKER, MIGRATION_VERSION);
        return true;
    }

    private static int migrationVersion(
            YamlConfiguration config,
            String path
    ) throws IOException {
        Object raw = config.get(path);
        if (raw == null) {
            return 0;
        }
        if (raw instanceof Integer value && value >= 0) {
            return value;
        }
        if (raw instanceof Long value
                && value >= 0L
                && value <= Integer.MAX_VALUE) {
            return value.intValue();
        }
        throw new IOException(
                "Ranks migration marker must be a non-negative integer: "
                        + path);
    }

    private Logger getLogger() {
        return plugin.getLogger();
    }
}
