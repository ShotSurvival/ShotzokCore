package com.shotzok.core;

import com.shotzok.core.text.ConfigText;
import com.sk89q.worldedit.IncompleteRegionException;
import com.sk89q.worldedit.LocalSession;
import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.regions.Region;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.logging.Level;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerKickEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.scheduler.BukkitTask;

/**
 * RTP portal/admin adapter. Portal entry and /rtp both submit immutable
 * snapshots to {@link RtpRequestCoordinator}; neither owns teleport logic.
 */
public final class ShotzokRtpPortalPlugin implements Listener, TabCompleter {
    private static final Pattern PORTAL_ID = Pattern.compile("[a-zA-Z0-9_-]+");
    private static final String ADMIN_PERMISSION = "shotzokcore.rtpportal.admin";

    private final ShotzokCorePlugin plugin;
    private final RtpConfigLoader configLoader;
    private final Map<String, Long> triggerDebounces = new HashMap<>();
    private final Set<String> missingWorldWarnings = new HashSet<>();
    private RtpLoadedConfig loaded;
    private RtpCooldownRepository cooldowns;
    private RtpRequestCoordinator coordinator;
    private BukkitTask cleanupTask;
    private boolean closing;
    private com.shotzok.visibility.AntiEspModule antiEsp;

    public ShotzokRtpPortalPlugin(ShotzokCorePlugin plugin) {
        this.plugin = plugin;
        this.configLoader = new RtpConfigLoader(plugin);
    }

    public void onEnable() {
        requireMain();
        loadInitialConfiguration();
        startVisibility();
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    public void onDisable() {
        requireMain();
        closing = true;
        if (antiEsp != null) antiEsp.close();
        if (cleanupTask != null) {
            cleanupTask.cancel();
            cleanupTask = null;
        }
        if (coordinator != null) {
            coordinator.close();
        }
        if (cooldowns != null) {
            cooldowns.close();
        }
        triggerDebounces.clear();
        HandlerList.unregisterAll(this);
    }

    public boolean onRtpCommand(CommandSender sender, String[] args) {
        requireMain();
        RtpCommandSnapshot command = loaded == null ? null : loaded.snapshot().command();
        boolean playerSender = sender instanceof Player;
        boolean permitted = playerSender
                && command != null
                && sender.hasPermission(command.permission());
        RtpCommandGate.Decision decision = RtpCommandGate.decide(
                playerSender,
                args.length,
                loaded != null && loaded.snapshot().enabled(),
                command,
                permitted);
        if (decision != RtpCommandGate.Decision.SUBMIT) {
            String key = switch (decision) {
                case PLAYER_ONLY -> "player-only";
                case USAGE -> "usage";
                case DISABLED -> "disabled";
                case NO_PERMISSION -> "no-permission";
                case SUBMIT -> throw new IllegalStateException("Unexpected submit decision.");
            };
            commandMessage(sender, command, key, Map.of());
            return true;
        }
        Player player = (Player) sender;
        submit(
                player,
                RtpRequestOrigin.COMMAND,
                command.target(),
                ignored -> true,
                commandFeedback(command));
        return true;
    }

    public boolean onCommand(
            CommandSender sender,
            Command command,
            String label,
            String[] args
    ) {
        requireMain();
        if (args.length == 0) {
            portalMessage(sender, "usage", Map.of());
            return true;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (!sender.hasPermission(ADMIN_PERMISSION)) {
            portalMessage(sender, "no-permission", Map.of());
            return true;
        }
        return switch (sub) {
            case "reload" -> {
                reload(sender);
                yield true;
            }
            case "list" -> {
                listPortals(sender);
                yield true;
            }
            case "delete" -> {
                if (args.length < 2) {
                    portalMessage(sender, "usage", Map.of());
                } else {
                    deletePortal(sender, normalizeId(args[1]));
                }
                yield true;
            }
            case "create" -> {
                if (!(sender instanceof Player player)) {
                    portalMessage(sender, "player-only", Map.of());
                } else if (args.length < 3) {
                    portalMessage(sender, "usage", Map.of());
                } else {
                    int size = args.length >= 4
                            ? parsePositiveInt(args[3], -1)
                            : yaml().getInt("defaults.target-size", 200);
                    createPortal(player, normalizeId(args[1]), args[2], size);
                }
                yield true;
            }
            default -> {
                portalMessage(sender, "usage", Map.of());
                yield true;
            }
        };
    }

    @Override
    public List<String> onTabComplete(
            CommandSender sender,
            Command command,
            String label,
            String[] args
    ) {
        if (!sender.hasPermission(ADMIN_PERMISSION)) {
            return List.of();
        }
        if (args.length == 1) {
            return startsWith(args[0], List.of("create", "delete", "list", "reload"));
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("delete")) {
            return startsWith(
                    args[1],
                    loaded == null ? List.of() : loaded.snapshot().portals().stream()
                            .map(RtpPortalDefinition::id).toList());
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("create")) {
            return startsWith(
                    args[2],
                    plugin.getServer().getWorlds().stream().map(World::getName).toList());
        }
        if (args.length == 4 && args[0].equalsIgnoreCase("create")) {
            return startsWith(args[3], List.of("200"));
        }
        return List.of();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        requireMain();
        Location to = event.getTo();
        if (to == null) {
            return;
        }
        if (coordinator != null
                && coordinator.handleMove(event.getPlayer(), event.getFrom(), to)) {
            return;
        }
        if (!movedBlock(event.getFrom(), to)
                || loaded == null
                || !loaded.snapshot().enabled()) {
            return;
        }
        RtpPortalDefinition portal = portalAt(to);
        if (portal != null) {
            enterPortal(event.getPlayer(), portal);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (TeleportMovement.damageCancelsWarmup(event)
                && event.getEntity() instanceof Player player
                && coordinator != null) {
            coordinator.handleDamage(player);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        cancelPlayer(event.getPlayer(), RtpCancellationReason.QUIT);
    }

    @EventHandler
    public void onKick(PlayerKickEvent event) {
        cancelPlayer(event.getPlayer(), RtpCancellationReason.KICKED);
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent event) {
        cancelPlayer(event.getEntity(), RtpCancellationReason.DIED);
    }

    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent event) {
        if (coordinator != null) {
            coordinator.handleWorldChange(event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        if (coordinator != null) {
            coordinator.handleExternalTeleport(
                    event.getPlayer(), event.getTo(), event.getCause());
        }
    }

    private void loadInitialConfiguration() {
        try {
            loaded = configLoader.load();
            startDurability(loaded.snapshot());
        } catch (IOException | RuntimeException exception) {
            loaded = null;
            plugin.getLogger().log(
                    Level.SEVERE,
                    "RTP configuration failed closed. Fix rtp-portals.yml and run "
                            + "/rtpportal reload.",
                    exception);
        }
    }

    private void startDurability(RtpConfigurationSnapshot snapshot) {
        Path database = plugin.getDataFolder().toPath()
                .resolve("data")
                .resolve("rtp")
                .resolve("cooldowns.db");
        cooldowns = new RtpCooldownRepository(
                database,
                snapshot.cooldownBusyTimeoutMillis(),
                snapshot.cooldownQueueCapacity());
        coordinator = new RtpRequestCoordinator(
                plugin, cooldowns, snapshot.maximumConcurrentRequests());
        cooldowns.open(System.currentTimeMillis()).whenComplete((ignored, failure) ->
                onMain(() -> {
                    if (failure != null) {
                        plugin.getLogger().log(
                                Level.SEVERE,
                                "RTP cooldown database failed integrity/startup checks; "
                                        + "all RTP requests remain unavailable.",
                                unwrap(failure));
                        return;
                    }
                    plugin.getLogger().info(
                            "RTP request engine READY with shared durable player cooldowns.");
                }));
        long cleanupTicks = snapshot.cooldownCleanupMinutes() * 60L * 20L;
        cleanupTask = plugin.getServer().getScheduler().runTaskTimer(
                plugin,
                () -> {
                    if (cooldowns != null && cooldowns.ready()) {
                        cooldowns.cleanup(System.currentTimeMillis())
                                .exceptionally(failure -> {
                                    plugin.getLogger().log(
                                            Level.WARNING,
                                            "RTP cooldown cleanup failed; records were retained.",
                                            unwrap(failure));
                                    return 0;
                                });
                    }
                },
                cleanupTicks,
                cleanupTicks);
    }

    private void reload(CommandSender sender) {
        startVisibility();
        try {
            RtpLoadedConfig refreshed = configLoader.load();
            if (coordinator != null) {
                coordinator.cancelAll(RtpCancellationReason.RELOADED);
            }
            loaded = refreshed;
            triggerDebounces.clear();
            missingWorldWarnings.clear();
            if (coordinator == null || cooldowns == null) {
                startDurability(refreshed.snapshot());
            } else {
                coordinator.updateCapacity(
                        refreshed.snapshot().maximumConcurrentRequests());
            }
            portalMessage(sender, "reloaded", Map.of());
        } catch (IOException | RuntimeException exception) {
            plugin.getLogger().log(
                    Level.SEVERE,
                    "RTP reload rejected unsafe configuration; previous immutable "
                            + "configuration remains active.",
                    exception);
            portalMessage(sender, "unavailable", Map.of());
        }
    }

    /**
     * Anti-ESP only shares the file: it reads rtp-portals.yml itself, so an RTP validation
     * failure never switches it off and an anti-esp typo never takes RTP down.
     */
    private void startVisibility() {
        com.shotzok.visibility.AntiEspConfig visibility;
        try {
            YamlConfiguration yaml = new YamlConfiguration();
            if (java.nio.file.Files.exists(configLoader.file())) yaml.load(configLoader.file().toFile());
            visibility = com.shotzok.visibility.AntiEspConfig.parse(yaml);
        } catch (IOException | org.bukkit.configuration.InvalidConfigurationException | RuntimeException exception) {
            plugin.getLogger().log(Level.SEVERE, antiEsp == null
                    ? "Invalid anti-esp configuration; anti-ESP stays disabled."
                    : "Invalid anti-esp configuration; previous anti-ESP settings remain active.", exception);
            if (antiEsp != null) return;
            visibility = com.shotzok.visibility.AntiEspConfig.DEFAULTS;
        }
        if (antiEsp == null) {
            antiEsp = new com.shotzok.visibility.AntiEspModule(plugin, visibility);
            antiEsp.enable();
        } else antiEsp.update(visibility);
    }

    private void enterPortal(Player player, RtpPortalDefinition portal) {
        if (!portal.permission().isBlank()
                && !player.hasPermission(portal.permission())) {
            if (markDebounced(player, portal)) {
                portalMessage(player, "no-permission", Map.of());
            }
            return;
        }
        if (!markDebounced(player, portal)) {
            return;
        }
        submit(
                player,
                RtpRequestOrigin.PORTAL,
                portal.target(),
                portal::contains,
                portalFeedback(portal));
    }

    private RtpRequestResult submit(
            Player player,
            RtpRequestOrigin origin,
            RtpTargetProfile target,
            java.util.function.Predicate<Location> guard,
            RtpRequestFeedback feedback
    ) {
        if (loaded == null || coordinator == null) {
            feedback.unavailable(player);
            return RtpRequestResult.UNAVAILABLE;
        }
        RtpConfigurationSnapshot snapshot = loaded.snapshot();
        RtpRequestSpec request = new RtpRequestSpec(
                origin,
                target.withCooldownSeconds(snapshot.rankBenefits().resolve(
                        target.cooldownSeconds(), player.hasPermission(snapshot.rankBenefits().permission()))),
                snapshot.safety(),
                snapshot.maximumAttempts(),
                snapshot.timeoutSeconds(),
                guard,
                feedback,
                snapshot.generateChunks());
        RtpRequestResult result = coordinator.request(player, request);
        if (result == RtpRequestResult.MISSING_WORLD
                && missingWorldWarnings.add(target.targetWorld())) {
            plugin.getLogger().warning(
                    "RTP target world '" + target.targetWorld()
                            + "' is unavailable for profile '" + target.id()
                            + "'; requests fail closed.");
        }
        return result;
    }

    private void createPortal(
            Player player,
            String id,
            String targetWorldName,
            int size
    ) {
        if (!validId(id)) {
            portalMessage(player, "invalid-id", Map.of());
            return;
        }
        if (size <= 0 || size > RtpTargetProfile.MAXIMUM_TARGET_SIZE) {
            portalMessage(player, "invalid-size", Map.of());
            return;
        }
        World targetWorld = plugin.getServer().getWorld(targetWorldName);
        if (targetWorld == null) {
            portalMessage(
                    player,
                    "target-world-missing",
                    Map.of("world", targetWorldName));
            return;
        }
        if (!plugin.getServer().getPluginManager().isPluginEnabled("FastAsyncWorldEdit")
                && !plugin.getServer().getPluginManager().isPluginEnabled("WorldEdit")) {
            portalMessage(player, "worldedit-missing", Map.of());
            return;
        }
        Selection selection = worldEditSelection(player);
        if (selection == null) {
            portalMessage(player, "selection-missing", Map.of());
            return;
        }
        if (!saveAndReload(player, yaml -> {
            String path = "portals." + id;
            yaml.set(path + ".enabled", true);
            yaml.set(path + ".source-world", selection.world());
            yaml.set(path + ".min.x", selection.minimumX());
            yaml.set(path + ".min.y", selection.minimumY());
            yaml.set(path + ".min.z", selection.minimumZ());
            yaml.set(path + ".max.x", selection.maximumX());
            yaml.set(path + ".max.y", selection.maximumY());
            yaml.set(path + ".max.z", selection.maximumZ());
            yaml.set(path + ".target-world", targetWorld.getName());
            yaml.set(path + ".target-center-x", yaml.getInt(
                    "defaults.target-center-x", 0));
            yaml.set(path + ".target-center-z", yaml.getInt(
                    "defaults.target-center-z", 0));
            yaml.set(path + ".target-size", size);
            yaml.set(path + ".warmup-seconds", yaml.getInt(
                    "defaults.warmup-seconds", 0));
            yaml.set(path + ".cooldown-seconds", yaml.getInt(
                    "defaults.cooldown-seconds", 60));
            yaml.set(path + ".cancel-on-damage", yaml.getBoolean(
                    "defaults.cancel-on-damage", false));
            yaml.set(path + ".permission", yaml.getString(
                            "defaults.permission-template",
                            "shotzokcore.rtpportal.use")
                    .replace("%id%", id));
        })) {
            return;
        }
        portalMessage(
                player,
                "created",
                Map.of(
                        "id", id,
                        "world", targetWorld.getName(),
                        "size", String.valueOf(size)));
    }

    private void deletePortal(CommandSender sender, String id) {
        if (!validId(id)) {
            portalMessage(sender, "invalid-id", Map.of());
            return;
        }
        if (loaded == null || !yaml().contains("portals." + id)) {
            portalMessage(sender, "not-found", Map.of("id", id));
            return;
        }
        if (saveAndReload(
                sender,
                yaml -> yaml.set("portals." + id, null))) {
            portalMessage(sender, "deleted", Map.of("id", id));
        }
    }

    private boolean saveAndReload(
            CommandSender sender,
            OwnerConfigLoader.ConfigMutation mutation
    ) {
        try {
            RtpLoadedConfig refreshed = configLoader.updatePortals(mutation);
            if (coordinator != null) {
                coordinator.cancelAll(RtpCancellationReason.RELOADED);
                coordinator.updateCapacity(
                        refreshed.snapshot().maximumConcurrentRequests());
            }
            loaded = refreshed;
            triggerDebounces.clear();
            return true;
        } catch (IOException | RuntimeException exception) {
            plugin.getLogger().log(
                    Level.SEVERE,
                    "Could not persist/reload RTP portal configuration.",
                    exception);
            portalMessage(sender, "unavailable", Map.of());
            return false;
        }
    }

    private Selection worldEditSelection(Player player) {
        try {
            com.sk89q.worldedit.entity.Player actor = BukkitAdapter.adapt(player);
            LocalSession session = WorldEdit.getInstance().getSessionManager().get(actor);
            Region region = session.getSelection(actor.getWorld());
            BlockVector3 minimum = region.getMinimumPoint();
            BlockVector3 maximum = region.getMaximumPoint();
            World world = BukkitAdapter.adapt(region.getWorld());
            String worldName = world == null
                    ? player.getWorld().getName()
                    : world.getName();
            return new Selection(
                    worldName,
                    minimum.x(),
                    minimum.y(),
                    minimum.z(),
                    maximum.x(),
                    maximum.y(),
                    maximum.z());
        } catch (IncompleteRegionException | RuntimeException | LinkageError exception) {
            return null;
        }
    }

    private void listPortals(CommandSender sender) {
        List<RtpPortalDefinition> portals =
                loaded == null ? List.of() : loaded.snapshot().portals();
        if (portals.isEmpty()) {
            portalMessage(sender, "list-empty", Map.of());
            return;
        }
        String list = String.join(
                ", ",
                portals.stream()
                        .map(RtpPortalDefinition::id)
                        .sorted(String.CASE_INSENSITIVE_ORDER)
                        .toList());
        portalMessage(sender, "list-header", Map.of("portals", list));
    }

    private RtpPortalDefinition portalAt(Location location) {
        if (loaded == null) {
            return null;
        }
        return loaded.snapshot().portals().stream()
                .filter(portal -> portal.contains(location))
                .findFirst()
                .orElse(null);
    }

    private boolean markDebounced(Player player, RtpPortalDefinition portal) {
        String key = player.getUniqueId() + ":" + portal.id();
        long now = System.currentTimeMillis();
        long until = triggerDebounces.getOrDefault(key, 0L);
        if (until > now) {
            return false;
        }
        int seconds = loaded == null
                ? 3
                : loaded.snapshot().triggerDebounceSeconds();
        triggerDebounces.put(key, now + seconds * 1_000L);
        return true;
    }

    private RtpRequestFeedback portalFeedback(RtpPortalDefinition portal) {
        return new RtpRequestFeedback() {
            @Override
            public void warmup(Player player, int seconds) {
                portalActionBar(
                        player, "enter", Map.of("seconds", String.valueOf(seconds)));
                portalSound(player, "sounds.enter");
            }

            @Override
            public void searching(Player player) {
                portalActionBar(player, "searching", Map.of());
            }

            @Override
            public void cooldown(Player player, long remainingSeconds) {
                portalActionBar(
                        player,
                        "cooldown",
                        Map.of("seconds", String.valueOf(remainingSeconds)));
            }

            @Override
            public void busy(Player player) {
                portalActionBar(player, "busy", Map.of());
            }

            @Override
            public void unavailable(Player player) {
                portalMessage(player, "unavailable", Map.of());
            }

            @Override
            public void cancelled(Player player, RtpCancellationReason reason) {
                String key = switch (reason) {
                    case DAMAGED -> "cancelled-damage";
                    case TIMEOUT -> "cancelled-timeout";
                    default -> "cancelled";
                };
                portalActionBar(player, key, Map.of());
            }

            @Override
            public void failed(Player player) {
                portalSound(player, "sounds.failed");
                portalMessage(player, "failed", Map.of());
            }

            @Override
            public void success(Player player, Location destination) {
                portalSound(player, "sounds.success");
                portalMessage(
                        player,
                        "teleporting",
                        Map.of("portal", portal.id()));
            }
        };
    }

    private RtpRequestFeedback commandFeedback(RtpCommandSnapshot command) {
        return new RtpRequestFeedback() {
            @Override
            public void warmup(Player player, int seconds) {
                commandMessage(
                        player,
                        command,
                        "warmup",
                        Map.of("seconds", String.valueOf(seconds)));
                commandSound(player, "warmup");
            }

            @Override
            public void searching(Player player) {
                commandMessage(player, command, "searching", Map.of());
            }

            @Override
            public void cooldown(Player player, long remainingSeconds) {
                commandMessage(
                        player,
                        command,
                        "cooldown",
                        Map.of("seconds", String.valueOf(remainingSeconds)));
            }

            @Override
            public void busy(Player player) {
                commandMessage(player, command, "busy", Map.of());
            }

            @Override
            public void unavailable(Player player) {
                commandMessage(player, command, "unavailable", Map.of());
            }

            @Override
            public void cancelled(Player player, RtpCancellationReason reason) {
                String key = switch (reason) {
                    case MOVED -> "cancelled-movement";
                    case DAMAGED -> "cancelled-damage";
                    default -> "cancelled";
                };
                commandMessage(player, command, key, Map.of());
                commandSound(player, "cancelled");
            }

            @Override
            public void failed(Player player) {
                commandMessage(player, command, "failed", Map.of());
                commandSound(player, "failed");
            }

            @Override
            public void success(Player player, Location destination) {
                commandMessage(
                        player,
                        command,
                        "success",
                        Map.of(
                                "world", destination.getWorld() == null
                                        ? command.target().targetWorld()
                                        : destination.getWorld().getName(),
                                "x", String.valueOf(destination.getBlockX()),
                                "y", String.valueOf(destination.getBlockY()),
                                "z", String.valueOf(destination.getBlockZ())));
                commandSound(player, "success");
            }
        };
    }

    private void commandMessage(
            CommandSender sender,
            RtpCommandSnapshot command,
            String key,
            Map<String, String> replacements
    ) {
        if (command == null) {
            sender.sendMessage(ConfigText.parse(
                    "&cRTP is unavailable. Contact an administrator."));
            return;
        }
        RtpMessageDelivery mode = command.delivery().getOrDefault(
                key, RtpMessageDelivery.CHAT);
        if (mode == RtpMessageDelivery.DISABLED) {
            return;
        }
        String raw = command.messages().getOrDefault(key, key);
        if (raw.isBlank()) {
            return;
        }
        String prefix = mode == RtpMessageDelivery.CHAT
                ? command.messages().getOrDefault("prefix", "")
                : "";
        Component rendered = ConfigText.parse(prefix + raw, replacements);
        if (mode == RtpMessageDelivery.ACTION_BAR && sender instanceof Player player) {
            player.sendActionBar(rendered);
        } else {
            sender.sendMessage(rendered);
        }
    }

    private void portalMessage(
            CommandSender sender,
            String key,
            Map<String, String> replacements
    ) {
        YamlConfiguration yaml = yamlOrNull();
        String raw = yaml == null
                ? "&cRTP is unavailable."
                : yaml.getString("messages." + key, key);
        if (raw == null || raw.isBlank()) {
            return;
        }
        String prefix = yaml == null ? "" : yaml.getString("messages.prefix", "");
        sender.sendMessage(ConfigText.parse(prefix + raw, replacements));
    }

    private void portalActionBar(
            Player player,
            String key,
            Map<String, String> replacements
    ) {
        YamlConfiguration yaml = yamlOrNull();
        if (yaml == null) {
            return;
        }
        String raw = yaml.getString("messages." + key, key);
        if (raw != null && !raw.isBlank()) {
            player.sendActionBar(ConfigText.parse(raw, replacements));
        }
    }

    private void portalSound(Player player, String path) {
        playSound(player, path);
    }

    private void commandSound(Player player, String key) {
        playSound(player, "command.sounds." + key);
    }

    private void playSound(Player player, String path) {
        YamlConfiguration yaml = yamlOrNull();
        if (yaml == null || !yaml.getBoolean(path + ".enabled", true)) {
            return;
        }
        String configured = yaml.getString(path + ".sound", "UI_BUTTON_CLICK");
        try {
            player.playSound(
                    player.getLocation(),
                    com.shotzok.core.sound.ConfiguredSoundAdapter.byName(configured),
                    (float) yaml.getDouble(path + ".volume", 0.8D),
                    (float) yaml.getDouble(path + ".pitch", 1.0D));
        } catch (IllegalArgumentException exception) {
            plugin.getLogger().warning(
                    "Invalid RTP sound at " + path + ".sound: " + configured);
        }
    }

    private void cancelPlayer(Player player, RtpCancellationReason reason) {
        if (coordinator != null) {
            coordinator.handleQuit(player, reason);
        }
        triggerDebounces.keySet().removeIf(
                key -> key.startsWith(player.getUniqueId() + ":"));
    }

    private YamlConfiguration yaml() {
        if (loaded == null) {
            throw new IllegalStateException("RTP configuration is unavailable.");
        }
        return loaded.yaml();
    }

    private YamlConfiguration yamlOrNull() {
        return loaded == null ? null : loaded.yaml();
    }

    private static boolean movedBlock(Location from, Location to) {
        if (from.getWorld() == null || to.getWorld() == null
                || !from.getWorld().equals(to.getWorld())) {
            return true;
        }
        return from.getBlockX() != to.getBlockX()
                || from.getBlockY() != to.getBlockY()
                || from.getBlockZ() != to.getBlockZ();
    }

    private static List<String> startsWith(String prefix, List<String> values) {
        String normalized = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
        return values.stream()
                .filter(value -> value.toLowerCase(Locale.ROOT).startsWith(normalized))
                .toList();
    }

    private static int parsePositiveInt(String raw, int fallback) {
        try {
            int parsed = Integer.parseInt(raw);
            return parsed > 0 ? parsed : fallback;
        } catch (NumberFormatException exception) {
            return fallback;
        }
    }

    private static String normalizeId(String raw) {
        return raw == null ? "" : raw.toLowerCase(Locale.ROOT);
    }

    private static boolean validId(String id) {
        return id != null && PORTAL_ID.matcher(id).matches();
    }

    private void onMain(Runnable action) {
        if (closing || !plugin.isEnabled()) {
            return;
        }
        if (Bukkit.isPrimaryThread()) {
            action.run();
        } else {
            plugin.getServer().getScheduler().runTask(plugin, action);
        }
    }

    private static Throwable unwrap(Throwable failure) {
        return failure instanceof CompletionException && failure.getCause() != null
                ? failure.getCause()
                : failure;
    }

    private static void requireMain() {
        if (!Bukkit.isPrimaryThread()) {
            throw new IllegalStateException("RTP module must run on the Paper main thread.");
        }
    }

    private record Selection(
            String world,
            int minimumX,
            int minimumY,
            int minimumZ,
            int maximumX,
            int maximumY,
            int maximumZ
    ) {
    }
}
