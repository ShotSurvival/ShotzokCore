package com.shotzok.modpanel;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.OwnerConfigLoader;
import com.shotzok.core.OwnerConfigProfile;
import com.shotzok.core.StaffSecurityConfigValidation;
import com.shotzok.core.text.ConfigText;
import com.shotzok.core.message.ConfiguredMessageAdapter;
import com.shotzok.core.message.ConfiguredMessageDispatcher;
import com.shotzok.core.message.MessageDelivery;
import com.shotzok.modpanel.ModPanelHolder.PunishmentType;
import com.shotzok.modpanel.sign.SignModerationListener;
import io.papermc.paper.event.player.AsyncChatEvent;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.model.user.User;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.Sound;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.plugin.RegisteredServiceProvider;

public final class ShotzokModPanelPlugin implements Listener, TabCompleter {
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    private final ShotzokCorePlugin plugin;
    private final OwnerConfigLoader configLoader;
    private final Set<UUID> frozenPlayers = new HashSet<>();
    private final Map<UUID, PendingInput> pendingInputs = new ConcurrentHashMap<>();
    private final Map<UUID, String> searches = new HashMap<>();
    private YamlConfiguration config;
    private ModPanelMenu menu;
    private ModPanelMenu helperMenu;
    private SignModerationListener signModeration;
    private LiteBansTemplates templates;
    private LiteBansBridge liteBans;
    private final Map<UUID, Long> freezeReminders = new HashMap<>();

    public ShotzokModPanelPlugin(ShotzokCorePlugin plugin) {
        this.plugin = plugin;
        this.configLoader = new OwnerConfigLoader(
                plugin,
                OwnerConfigProfile.MOD_PANEL);
    }

    public void onEnable() {
        initializeConfig();
        org.bukkit.plugin.Plugin integration = Bukkit.getPluginManager().getPlugin("LiteBans");
        if (integration != null && integration.isEnabled()) {
            try {
                this.liteBans = new LiteBansBridge(this);
                reloadTemplates();
            } catch (RuntimeException | LinkageError exception) {
                plugin.getLogger().warning("[ModPanel] LiteBans integration unavailable: " + exception.getClass().getSimpleName());
            }
        }
        this.menu = new ModPanelMenu(this);
        this.helperMenu = new ModPanelMenu(this, true);
        this.signModeration = new SignModerationListener(this);
        this.signModeration.reload(config);
        Bukkit.getPluginManager().registerEvents(this, plugin);
        Bukkit.getPluginManager().registerEvents(menu, plugin);
        Bukkit.getPluginManager().registerEvents(helperMenu, plugin);
        Bukkit.getPluginManager().registerEvents(signModeration, plugin);
    }

    public void onDisable() {
        pendingInputs.clear();
        searches.clear();
        frozenPlayers.clear();
        freezeReminders.clear();
        if (liteBans != null) liteBans.close();
        if (menu != null) menu.closeAll();
    }

    public boolean onHelperCommand(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) { message(sender, "player-only", Map.of()); return true; }
        if (!canOpenHelper(player)) { message(player, "no-permission", Map.of()); return true; }
        pendingInputs.remove(player.getUniqueId());
        if (args.length > 0) {
            setSearch(player, String.join(" ", args));
            if (helperMenu.openExact(player, search(player))) return true;
        }
        helperMenu.openPlayers(player, 0, search(player));
        return true;
    }

    public org.bukkit.configuration.ConfigurationSection helperConfig() {
        var configured = config.getConfigurationSection("helper-panel");
        return configured == null ? new YamlConfiguration() : configured;
    }

    public boolean canOpenHelper(Player player) {
        var settings = helperConfig();
        String permission = settings.getString("access-permission", "shotzokcore.reports.staff");
        return config.isConfigurationSection("helper-panel") && settings.getBoolean("enabled", true)
                && !permission.isBlank() && player.hasPermission(permission);
    }

    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
            if (!sender.hasPermission("shotzokcore.modpanel.reload")) {
                message(sender, "no-permission", Map.of());
                return true;
            }
            if (!reloadConfigSafely()) {
                return true;
            }
            message(sender, "reloaded", Map.of());
            return true;
        }

        if (!(sender instanceof Player player)) {
            message(sender, "player-only", Map.of());
            return true;
        }
        if (!player.hasPermission("shotzokcore.modpanel.use")) {
            message(player, "no-permission", Map.of());
            return true;
        }

        pendingInputs.remove(player.getUniqueId());
        if (args.length > 0) {
            searches.put(player.getUniqueId(), String.join(" ", args));
            if (menu.openExact(player, String.join(" ", args))) return true;
        }
        open(player);
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 1 && sender.hasPermission("shotzokcore.modpanel.reload")) {
            return filter(List.of("reload"), args[0]);
        }
        return List.of();
    }

    public void open(Player player) {
        pendingInputs.remove(player.getUniqueId());
        menu.openPlayers(player, 0, searches.getOrDefault(player.getUniqueId(), ""));
    }

    public void setSearch(Player player, String search) {
        if (search == null || search.isBlank()) {
            searches.remove(player.getUniqueId());
            return;
        }
        searches.put(player.getUniqueId(), search.trim());
    }

    public String search(Player player) {
        return searches.getOrDefault(player.getUniqueId(), "");
    }

    public void beginSearch(Player player) { beginSearch(player, false); }

    public void beginSearch(Player player, boolean helper) {
        startInput(player, PendingInput.search(helper));
        player.closeInventory();
        message(player, "search-prompt", Map.of("seconds", Integer.toString(config.getInt("input.timeout-seconds", 60))));
    }

    public void beginCustomReason(Player player, UUID targetUuid, PunishmentType type) {
        if (!player.hasPermission("shotzokcore.modpanel.customreason")) {
            message(player, "no-permission", Map.of());
            return;
        }
        startInput(player, PendingInput.customReason(targetUuid, type));
        player.closeInventory();
        message(player, "custom-reason-prompt", Map.of("type", type.name().toLowerCase(Locale.ROOT)));
    }

    /**
     * Runs after the Admin Panel key prompt (LOWEST). A line another prompt
     * already consumed - above all an admin key - never becomes a search or a
     * punishment reason; this prompt is dropped instead of capturing the
     * player's next ordinary chat line.
     */
    @EventHandler(priority = EventPriority.LOW)
    public void onChat(AsyncChatEvent event) {
        PendingInput input = pendingInputs.remove(event.getPlayer().getUniqueId());
        if (input == null) {
            return;
        }
        if (event.isCancelled()) {
            Player player = event.getPlayer();
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (player.isOnline()) message(player, "input-cancelled", Map.of());
            });
            return;
        }
        event.setCancelled(true);
        String message = PLAIN.serialize(event.message()).trim();
        Bukkit.getScheduler().runTask(plugin, () -> handleInput(event.getPlayer(), input, message));
    }

    private void handleInput(Player player, PendingInput input, String text) {
        if (!player.isOnline() || (input.helper() ? !canOpenHelper(player) : !player.hasPermission("shotzokcore.modpanel.use"))) return;
        ModPanelMenu menu = input.helper() ? helperMenu : this.menu;
        if (text.equalsIgnoreCase("cancel")) {
            message(player, "input-cancelled", Map.of());
            if (input.kind() == PendingInput.Kind.SEARCH) menu.returnToPlayers(player);
            else menu.openReasons(player, input.targetUuid(), input.punishmentType());
            return;
        }
        if (input.kind() == PendingInput.Kind.SEARCH) {
            setSearch(player, text);
            if (menu.openExact(player, text)) return;
            menu.openPlayers(player, 0, search(player));
            return;
        }
        String reason = sanitizeReason(text);
        if (!safeCustomReason(reason)) {
            message(player, "invalid-reason", Map.of());
            menu.openReasons(player, input.targetUuid(), input.punishmentType());
            return;
        }
        menu.openConfirm(player, input.targetUuid(), input.punishmentType(), reason);
    }

    private void startInput(Player player, PendingInput input) {
        pendingInputs.put(player.getUniqueId(), input);
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (pendingInputs.remove(player.getUniqueId(), input) && player.isOnline())
                message(player, input.helper() ? "helper-input-expired" : "input-expired", Map.of());
        }, 20L * Math.max(10, config.getInt("input.timeout-seconds", 60)));
    }

    static boolean safeCustomReason(String reason) {
        // LiteBans accepts flags anywhere in a command; free text must not inject them.
        return reason != null && !reason.isBlank() && reason.length() <= 96
                && reason.chars().noneMatch(Character::isISOControl)
                && java.util.Arrays.stream(reason.split("\\s+")).noneMatch(word -> word.startsWith("-")
                        || word.matches("(?i)(server|duration|template):.*"));
    }

    public void kick(Player moderator, Player target) {
        if (!canActOn(moderator, target, "shotzokcore.modpanel.kick")) {
            return;
        }
        String reason = config.getString("actions.kick.reason", "Staff action");
        target.kick(component(config.getString("actions.kick.message", "&cYou were kicked by staff.").replace("%reason%", reason)));
        logAction(moderator, target.getName(), "kick", reason);
        message(moderator, "kicked", Map.of("player", target.getName(), "reason", reason));
    }

    public void toggleFreeze(Player moderator, Player target) {
        if (!canActOn(moderator, target, "shotzokcore.modpanel.freeze")) {
            return;
        }
        if (frozenPlayers.remove(target.getUniqueId())) {
            message(target, "freeze-removed-target", Map.of());
            message(moderator, "freeze-removed-staff", Map.of("player", target.getName()));
            logAction(moderator, target.getName(), "unfreeze", "");
            return;
        }
        frozenPlayers.add(target.getUniqueId());
        message(target, "freeze-added-target", Map.of());
        message(moderator, "freeze-added-staff", Map.of("player", target.getName()));
        logAction(moderator, target.getName(), "freeze", "");
    }

    public boolean frozen(Player player) {
        return frozenPlayers.contains(player.getUniqueId());
    }

    /**
     * Handles the standalone /invsee, /ecsee and /ecclear staff commands.
     *
     * <p>All three require a live target. Bukkit exposes no way to read or
     * write an offline player's inventory, and this plugin deliberately uses
     * no NMS, so an offline target is refused with a clear message rather than
     * silently showing empty containers.
     */
    public boolean onStaffInventoryCommand(
            CommandSender sender, String name, String[] args) {
        if (!(sender instanceof Player moderator)) {
            message(sender, "player-only", Map.of());
            return true;
        }
        if (args.length < 1) {
            message(moderator, "staff-inventory-usage",
                    Map.of("command", name));
            return true;
        }
        Player target = Bukkit.getPlayerExact(args[0]);
        if (target == null) {
            message(moderator, "player-not-found",
                    Map.of("player", args[0]));
            return true;
        }
        switch (name) {
            case "invsee" -> openInventory(moderator, target);
            case "ecsee" -> openEnderChest(moderator, target);
            case "ecclear" -> clearEnderChest(moderator, target, args);
            case "invclear" -> clearInventory(moderator, target, args);
            default -> message(moderator, "staff-inventory-usage",
                    Map.of("command", name));
        }
        return true;
    }

    /**
     * Clears the whole player inventory, armour and offhand included, matching
     * what staff expect from "clear". Destructive and irreversible, so it takes
     * the same explicit "confirm" argument as the other destructive tools.
     */
    private void clearInventory(
            Player moderator, Player target, String[] args) {
        if (!canActOn(moderator, target, "shotzokcore.modpanel.invclear")) {
            return;
        }
        if (args.length < 2 || !args[1].equalsIgnoreCase("confirm")) {
            message(moderator, "invclear-confirm",
                    Map.of("player", target.getName()));
            return;
        }
        target.getInventory().clear();
        target.getInventory().setArmorContents(null);
        target.getInventory().setItemInOffHand(null);
        target.updateInventory();
        message(moderator, "invclear-done",
                Map.of("player", target.getName()));
        logAction(moderator, target.getName(), "invclear", "");
    }

    /**
     * Clearing is destructive and irreversible, so it follows the same explicit
     * "confirm" argument the other destructive staff tools use.
     */
    private void clearEnderChest(
            Player moderator, Player target, String[] args) {
        if (!canActOn(moderator, target, "shotzokcore.modpanel.ecclear")) {
            return;
        }
        if (args.length < 2 || !args[1].equalsIgnoreCase("confirm")) {
            message(moderator, "ecclear-confirm",
                    Map.of("player", target.getName()));
            return;
        }
        target.getEnderChest().clear();
        message(moderator, "ecclear-done",
                Map.of("player", target.getName()));
        logAction(moderator, target.getName(), "ecclear", "");
    }

    public void openInventory(Player moderator, Player target) {
        if (!canActOn(moderator, target, "shotzokcore.modpanel.invsee")) {
            return;
        }
        moderator.openInventory(target.getInventory());
        logAction(moderator, target.getName(), "invsee", "");
    }

    public void openEnderChest(Player moderator, Player target) {
        if (!canActOn(moderator, target, "shotzokcore.modpanel.endersee")) {
            return;
        }
        moderator.openInventory(target.getEnderChest());
        logAction(moderator, target.getName(), "endersee", "");
    }

    public void punish(Player moderator, UUID targetUuid, ModerationChoice choice) {
        punish(moderator, targetUuid, choice, false);
    }

    public void punishHelper(Player moderator, UUID targetUuid, ModerationChoice choice) {
        if (!canOpenHelper(moderator) || choice.type() != PunishmentType.MUTE || choice.custom()) {
            message(moderator, "no-permission", Map.of()); return;
        }
        punish(moderator, targetUuid, choice, true);
    }

    private void punish(Player moderator, UUID targetUuid, ModerationChoice choice, boolean helper) {
        PunishmentType type = choice.type();
        OfflinePlayer offlineTarget = Bukkit.getOfflinePlayer(targetUuid);
        String permission = helper ? "litebans.mute" : type == PunishmentType.BAN ? "shotzokcore.modpanel.ban" : "shotzokcore.modpanel.mute";
        if (!canActOn(moderator, offlineTarget, permission)) {
            return;
        }
        String targetName = offlineTarget.getName();
        if (targetName == null || targetName.isBlank()) {
            message(moderator, "player-not-found", Map.of());
            return;
        }
        if (!templatesReady() || !templates.fingerprint().equals(choice.revision())) {
            message(moderator, "presets-unavailable", Map.of());
            return;
        }
        var preset = choice.custom() ? null : templates.find(type, choice.template());
        if (choice.custom() ? !moderator.hasPermission("shotzokcore.modpanel.customreason") || !safeCustomReason(choice.reason())
                : preset == null || !(helper ? canUseHelperPreset(moderator, preset) : canUsePreset(moderator, preset))) {
            message(moderator, "no-permission", Map.of());
            return;
        }
        liteBans.submit(moderator, targetUuid, targetName, choice);
    }

    public LiteBansTemplates templates() { return templates; }

    public boolean templatesReady() {
        return liteBans != null && Bukkit.getPluginManager().isPluginEnabled("LiteBans")
                && templates != null && templates.unchanged();
    }

    public boolean templateAvailable(PunishmentType type, String id) {
        return templatesReady() && templates.find(type, id) != null;
    }

    public boolean canUsePreset(Player moderator, LiteBansTemplates.Preset preset) {
        String action = preset.type().name().toLowerCase(Locale.ROOT);
        return moderator.hasPermission("shotzokcore.modpanel." + action)
                && nativePresetPermission(moderator, preset);
    }

    private boolean nativePresetPermission(Player moderator, LiteBansTemplates.Preset preset) {
        return moderator.hasPermission("litebans." + preset.type().name().toLowerCase(Locale.ROOT))
                && (preset.permission().isBlank() || moderator.hasPermission(preset.permission()));
    }

    public boolean canUseHelperPreset(Player moderator, LiteBansTemplates.Preset preset) {
        return canOpenHelper(moderator) && preset.type() == PunishmentType.MUTE && nativePresetPermission(moderator, preset);
    }

    public boolean canUnmute(Player player) {
        return canOpenHelper(player) && (player.hasPermission("litebans.unmute") || player.hasPermission("litebans.unmute.own"));
    }

    public void unmuteHelper(Player moderator, UUID target) {
        if (!canUnmute(moderator)) { message(moderator, "no-permission", Map.of()); return; }
        OfflinePlayer player = Bukkit.getOfflinePlayer(target);
        String permission = moderator.hasPermission("litebans.unmute") ? "litebans.unmute" : "litebans.unmute.own";
        if (!canActOn(moderator, player, permission)) return;
        if (player.getName() == null) { message(moderator, "player-not-found", Map.of()); return; }
        if (liteBans == null || !Bukkit.getPluginManager().isPluginEnabled("LiteBans")) {
            message(moderator, "presets-unavailable", Map.of()); return;
        }
        liteBans.unmute(moderator, target, player.getName());
    }

    public void loadMuteStatus(Player viewer, UUID target, java.util.function.Consumer<MuteStatus> callback) {
        if (canOpenHelper(viewer) && viewer.hasPermission("litebans.checkmute") && liteBans != null
                && Bukkit.getPluginManager().isPluginEnabled("LiteBans")) liteBans.loadMuteStatus(target, callback);
        else Bukkit.getScheduler().runTask(plugin, () -> callback.accept(MuteStatus.of(MuteStatus.State.UNAVAILABLE)));
    }

    /**
     * The player's own LiteBans mute, for features that refuse muted players (update
     * reviews). Unlike {@link #loadMuteStatus} it needs no staff permission: nothing is shown
     * to anyone. UNAVAILABLE without LiteBans or when the lookup is busy or times out.
     */
    public void loadOwnMuteStatus(UUID player, java.util.function.Consumer<MuteStatus> callback) {
        if (liteBans != null && Bukkit.getPluginManager().isPluginEnabled("LiteBans")) liteBans.loadMuteStatus(player, callback);
        else Bukkit.getScheduler().runTask(plugin, () -> callback.accept(MuteStatus.of(MuteStatus.State.UNAVAILABLE)));
    }

    public void openHelperReports(Player player, Runnable back, org.bukkit.inventory.ItemStack backItem) {
        if (!canOpenHelper(player) || !player.hasPermission("shotzokcore.reports.staff")) {
            message(player, "no-permission", Map.of()); return;
        }
        if (backItem == null) {
            plugin.discordReports().onCommand(player, "reports", new String[0]);
            return;
        }
        plugin.discordReports().openFromPanel(player, () -> {
            if (canOpenHelper(player)) back.run(); else player.closeInventory();
        }, backItem);
    }

    private void reloadTemplates() {
        templates = null;
        var integration = Bukkit.getPluginManager().getPlugin("LiteBans");
        if (liteBans == null || integration == null || !integration.isEnabled()) return;
        try {
            templates = LiteBansTemplates.load(integration.getDataFolder().toPath().resolve("templates.yml"));
            plugin.getLogger().info("[ModPanel] Loaded " + templates.presets().size() + " LiteBans presets.");
            var rules = config.getConfigurationSection("sign-moderation.rules");
            if (rules != null && config.getBoolean("sign-moderation.enabled", true)) for (String id : rules.getKeys(false)) {
                if (!rules.getBoolean(id + ".enabled", true)) continue;
                PunishmentType type = PunishmentType.valueOf(rules.getString(id + ".action", "MUTE"));
                String name = rules.getString(id + ".template", "");
                if (templates.find(type, name) == null) plugin.getLogger().warning(
                        "[ModPanel] Automatic moderation rule " + id + " has no LiteBans preset " + name + ". Text remains blocked; punishment is disabled.");
            }
        } catch (IOException exception) {
            plugin.getLogger().warning("[ModPanel] Presets unavailable: " + exception.getMessage());
        }
    }

    public boolean canActOn(Player moderator, Player target, String permission) {
        return canActOn(moderator, (OfflinePlayer) target, permission);
    }

    public boolean canActOn(Player moderator, OfflinePlayer target, String permission) {
        if (!moderator.hasPermission(permission)) {
            message(moderator, "no-permission", Map.of());
            return false;
        }
        if (!config.getBoolean("safety.allow-self-actions", false) && moderator.getUniqueId().equals(target.getUniqueId())) {
            message(moderator, "cannot-act-self", Map.of());
            return false;
        }
        if (targetExempt(target) && !moderator.hasPermission("shotzokcore.modpanel.bypass-exempt")) {
            message(moderator, "target-exempt", Map.of("player", targetName(target)));
            return false;
        }
        return true;
    }

    private boolean targetExempt(OfflinePlayer target) {
        Player online = target.getPlayer();
        if (online != null) {
            return online.hasPermission("shotzokcore.modpanel.exempt");
        }
        LuckPerms api = luckPerms().orElse(null);
        if (api == null) {
            plugin.getLogger().warning("[ModPanel] Blocking offline action for " + targetName(target) + " because LuckPerms is unavailable.");
            return true;
        }
        User user = api.getUserManager().getUser(target.getUniqueId());
        if (user == null) {
            api.getUserManager().loadUser(target.getUniqueId())
                    .exceptionally(throwable -> {
                        plugin.getLogger().warning("[ModPanel] LuckPerms lookup failed for " + targetName(target) + ": " + throwable.getMessage());
                        return null;
                    });
            plugin.getLogger().info("[ModPanel] Loading permissions for " + targetName(target) + "; retry the action shortly.");
            return true;
        }
        return user.getCachedData().getPermissionData().checkPermission("shotzokcore.modpanel.exempt").asBoolean();
    }

    private String targetName(OfflinePlayer target) {
        String name = target.getName();
        return name == null || name.isBlank() ? target.getUniqueId().toString() : name;
    }

    private Optional<LuckPerms> luckPerms() {
        RegisteredServiceProvider<LuckPerms> provider = plugin.getServer().getServicesManager().getRegistration(LuckPerms.class);
        return provider == null ? Optional.empty() : Optional.of(provider.getProvider());
    }

    @EventHandler(ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        if (!frozen(event.getPlayer()) || event.getTo() == null) {
            return;
        }
        if (event.getFrom().getX() == event.getTo().getX()
                && event.getFrom().getY() == event.getTo().getY()
                && event.getFrom().getZ() == event.getTo().getZ()) {
            return;
        }
        event.setCancelled(true);
        long now = System.currentTimeMillis();
        if (config.getBoolean("freeze.remind-on-move", true)
                && now - freezeReminders.getOrDefault(event.getPlayer().getUniqueId(), 0L) >= 3_000) {
            freezeReminders.put(event.getPlayer().getUniqueId(), now);
            message(event.getPlayer(), "freeze-added-target", Map.of());
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        if (frozen(event.getPlayer()) && config.getBoolean("freeze.cancel-teleport", true)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        if (!frozen(event.getPlayer()) || config.getBoolean("freeze.allow-commands", false)) {
            return;
        }
        String command = event.getMessage().split(" ")[0].toLowerCase(Locale.ROOT);
        for (String allowed : config.getStringList("freeze.allowed-commands")) {
            if (command.equalsIgnoreCase(allowed.startsWith("/") ? allowed : "/" + allowed)) {
                return;
            }
        }
        event.setCancelled(true);
        message(event.getPlayer(), "freeze-added-target", Map.of());
    }

    @EventHandler(ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        if (frozen(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        if (frozen(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent event) {
        if (frozen(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) {
        if (frozen(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onInventoryClick(InventoryClickEvent event) {
        if (event.getWhoClicked() instanceof Player player && frozen(player) && !(event.getView().getTopInventory().getHolder() instanceof ModPanelHolder)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player player && frozen(player) && config.getBoolean("freeze.cancel-damage", true)) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        pendingInputs.remove(event.getPlayer().getUniqueId());
        searches.remove(event.getPlayer().getUniqueId());
        freezeReminders.remove(event.getPlayer().getUniqueId());
        menu.forget(event.getPlayer().getUniqueId());
        helperMenu.forget(event.getPlayer().getUniqueId());
        if (config.getBoolean("freeze.clear-on-quit", true)) {
            frozenPlayers.remove(event.getPlayer().getUniqueId());
        }
    }

    public void play(Player player, String path) {
        if (!config.getBoolean(path + ".enabled", true)) {
            return;
        }
        Sound sound;
        try {
            sound = com.shotzok.core.sound.ConfiguredSoundAdapter.byName(config.getString(path + ".sound", "UI_BUTTON_CLICK"));
        } catch (IllegalArgumentException exception) {
            return;
        }
        player.playSound(player.getLocation(), sound, (float) config.getDouble(path + ".volume", 0.8D), (float) config.getDouble(path + ".pitch", 1.0D));
    }

    public YamlConfiguration getConfig() {
        return config;
    }

    public ShotzokCorePlugin bukkitPlugin() {
        return plugin;
    }

    public void message(CommandSender sender, String key, Map<String, String> replacements) {
        if (!config.contains("messages." + key)) return;
        try {
            ConfiguredMessageDispatcher.send(sender, ConfiguredMessageAdapter.read(
                    config, "messages." + key, MessageDelivery.CHAT), replacements);
        } catch (IOException e) { plugin.getLogger().warning(e.getMessage()); }
    }

    public Component component(String input) {
        return ConfigText.item(input == null ? "" : input, Map.of());
    }

    public String replace(String input, Map<String, String> replacements) {
        String output = input == null ? "" : input;
        for (Map.Entry<String, String> entry : replacements.entrySet()) {
            output = output.replace("%" + entry.getKey() + "%", entry.getValue());
        }
        return output;
    }

    public String sanitizeReason(String reason) {
        String raw = reason == null ? "" : reason.trim();
        raw = raw.replace("\n", " ").replace("\r", " ");
        return raw.length() > 96 ? raw.substring(0, 96) : raw;
    }

    public List<String> filter(List<String> values, String prefix) {
        String lower = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
        return values.stream().filter(value -> value.toLowerCase(Locale.ROOT).startsWith(lower)).toList();
    }

    private void initializeConfig() {
        try {
            this.config = configLoader.loadInitialValidated(
                    StaffSecurityConfigValidation::modPanel);
            logConfigMutation();
        } catch (IOException exception) {
            plugin.getLogger().severe(
                    "Could not initialize mod-panel.yml: "
                            + exception.getMessage());
            throw new IllegalStateException(
                    "Could not initialize mod-panel.yml.",
                    exception);
        }
    }

    private boolean reloadConfigSafely() {
        OwnerConfigLoader.ReloadResult<YamlConfiguration> result =
                configLoader.reloadValidated(
                        StaffSecurityConfigValidation::modPanel);
        if (!result.accepted()) {
            return false;
        }
        this.config = result.value();
        pendingInputs.clear();
        menu.closeAll();
        reloadTemplates();
        signModeration.reload(config);
        logConfigMutation();
        return true;
    }

    private void logConfigMutation() {
        if (configLoader.lastLoadMutated()) {
            plugin.getLogger().info(
                    "Updated mod-panel.yml with missing default options.");
        }
    }

    private void logAction(Player moderator, String target, String action, String reason) {
        if (!config.getBoolean("logging.enabled", true)) {
            return;
        }
        plugin.getLogger().info("[ModPanel] " + moderator.getName() + " used " + action + " on " + target + (reason == null || reason.isBlank() ? "" : " (" + reason + ")"));
    }

    private record PendingInput(Kind kind, UUID targetUuid, PunishmentType punishmentType, UUID token, boolean helper) {
        enum Kind {
            SEARCH,
            CUSTOM_REASON
        }

        static PendingInput search(boolean helper) {
            return new PendingInput(Kind.SEARCH, null, null, UUID.randomUUID(), helper);
        }

        static PendingInput customReason(UUID targetUuid, PunishmentType type) {
            return new PendingInput(Kind.CUSTOM_REASON, targetUuid, type, UUID.randomUUID(), false);
        }
    }
}
