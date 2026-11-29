package com.shotzok.doublejump;

import com.shotzok.core.OwnerConfigLoader;
import com.shotzok.core.OwnerConfigProfile;
import com.shotzok.core.WorldTravelConfigValidation;
import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.text.ConfigText;
import com.sk89q.worldedit.IncompleteRegionException;
import com.sk89q.worldedit.LocalSession;
import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.regions.Region;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerToggleFlightEvent;
import org.bukkit.util.Vector;

public final class ShotzokDoubleJumpPlugin implements Listener {
    private static final Pattern REGION_ID = Pattern.compile("[a-zA-Z0-9_-]+");

    private final ShotzokCorePlugin plugin;
    private final OwnerConfigLoader configLoader;
    private final Set<UUID> grantedFlight = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Long> cooldownUntil = new ConcurrentHashMap<>();
    private YamlConfiguration config;
    private List<DoubleJumpRegion> regions = List.of();
    private List<DoubleJumpTier> tiers = List.of();
    // Read on every move while flight is granted: cached when the config is published.
    private boolean moduleEnabled = true;
    private String usePermission = "shotzokcore.doublejump.use";

    public ShotzokDoubleJumpPlugin(ShotzokCorePlugin plugin) {
        this.plugin = plugin;
        this.configLoader = new OwnerConfigLoader(
                plugin,
                OwnerConfigProfile.DOUBLE_JUMP);
    }

    public void onEnable() {
        initializeConfig();
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        Bukkit.getScheduler().runTask(plugin, this::refreshOnlinePlayers);
    }

    public void onDisable() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            revokeGrantedFlight(player);
        }
        grantedFlight.clear();
        cooldownUntil.clear();
    }

    public boolean onCommand(CommandSender sender, String[] args) {
        if (!sender.hasPermission("shotzokcore.doublejump.admin")) {
            message(sender, "no-permission", Map.of());
            return true;
        }
        if (args.length == 1 && args[0].equalsIgnoreCase("reload")) {
            if (!reloadConfigSafely()) {
                return true;
            }
            refreshOnlinePlayers();
            message(sender, "reloaded", Map.of());
            return true;
        }
        if (args.length == 1 && args[0].equalsIgnoreCase("list")) {
            listRegions(sender);
            return true;
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("delete")) {
            deleteRegion(sender, args[1]);
            return true;
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("create")) {
            if (!(sender instanceof Player player)) {
                message(sender, "player-only", Map.of());
                return true;
            }
            createRegion(player, args[1]);
            return true;
        }
        message(sender, "usage", Map.of());
        return true;
    }

    public List<String> onTabComplete(CommandSender sender, String[] args) {
        if (!sender.hasPermission("shotzokcore.doublejump.admin")) {
            return List.of();
        }
        if (args.length == 1) {
            return matches(args[0], List.of("create", "delete", "list", "reload"));
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("delete")) {
            return matches(args[1], regions.stream().map(DoubleJumpRegion::id).toList());
        }
        return List.of();
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Bukkit.getScheduler().runTask(plugin, () -> refreshFlight(event.getPlayer()));
    }

    /**
     * Whether the player's current flight permission was granted by this module.
     * Other modules that snapshot and later restore flight state (events) must
     * not persist this flight: once restored it is no longer tracked here and
     * would never be revoked, leaving the player with permanent survival flight.
     */
    public boolean isGrantedFlight(UUID playerId) {
        return playerId != null && grantedFlight.contains(playerId);
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        // Respawning resets survival abilities and may move the player into or out
        // of a region without a teleport event. Re-evaluate once the respawn applied
        // so tracking never outlives the flight it describes.
        Player player = event.getPlayer();
        cooldownUntil.remove(player.getUniqueId());
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (player.isOnline()) {
                refreshFlight(player);
            }
        });
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        revokeGrantedFlight(player);
        cooldownUntil.remove(player.getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        Location to = event.getTo();
        if (to == null) {
            return;
        }
        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();
        boolean changedBlock = changedBlock(event.getFrom(), to);
        Long cooldown = cooldownUntil.get(uuid);
        boolean canRearm = cooldown != null && player.isOnGround()
                && System.currentTimeMillis() >= cooldown;
        if (changedBlock || canRearm || grantedFlight.contains(uuid)) {
            refreshFlight(player, to);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        Bukkit.getScheduler().runTask(plugin, () -> refreshFlight(event.getPlayer()));
    }

    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent event) {
        refreshFlight(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onGameModeChange(PlayerGameModeChangeEvent event) {
        Bukkit.getScheduler().runTask(plugin, () -> refreshFlight(event.getPlayer()));
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onToggleFlight(PlayerToggleFlightEvent event) {
        Player player = event.getPlayer();
        if (!event.isFlying() || !grantedFlight.remove(player.getUniqueId())) {
            return;
        }
        event.setCancelled(true);
        player.setFlying(false);
        player.setAllowFlight(false);

        DoubleJumpTier tier = eligibleTier(player);
        if (tier == null || regionAt(player.getLocation()) == null) {
            return;
        }

        long cooldown = Math.max(0L, config.getLong("cooldown-millis", 650L));
        cooldownUntil.put(player.getUniqueId(), System.currentTimeMillis() + cooldown);
        Vector direction = player.getLocation().getDirection().setY(0);
        if (direction.lengthSquared() > 0.0001D) {
            direction.normalize().multiply(tier.forwardStrength());
        }
        player.setVelocity(new Vector(direction.getX(), tier.upwardStrength(), direction.getZ()));
        player.setFallDistance(0.0F);
        playEffects(player);
    }

    private void refreshOnlinePlayers() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            refreshFlight(player);
        }
    }

    private void refreshFlight(Player player) {
        refreshFlight(player, player.getLocation());
    }

    private void refreshFlight(Player player, Location location) {
        UUID uuid = player.getUniqueId();
        if (regionAt(location) == null || eligibleTier(player) == null) {
            revokeGrantedFlight(player);
            return;
        }
        boolean ready = player.isOnGround()
                && System.currentTimeMillis() >= cooldownUntil.getOrDefault(uuid, 0L);
        if (!ready) {
            return;
        }
        cooldownUntil.remove(uuid);
        if (!player.getAllowFlight()) {
            player.setAllowFlight(true);
            grantedFlight.add(uuid);
        }
    }

    private DoubleJumpTier eligibleTier(Player player) {
        if (!moduleEnabled
                || !validGameMode(player.getGameMode())
                || player.isDead()
                || player.isInsideVehicle()
                || player.isGliding()) {
            return null;
        }
        String permission = usePermission;
        if (permission != null && !permission.isBlank() && !player.hasPermission(permission)) {
            return null;
        }
        return DoubleJumpTierSelector.select(tiers, player::hasPermission);
    }

    private boolean validGameMode(GameMode gameMode) {
        return gameMode == GameMode.SURVIVAL || gameMode == GameMode.ADVENTURE;
    }

    private void revokeGrantedFlight(Player player) {
        if (!grantedFlight.remove(player.getUniqueId())) {
            return;
        }
        if (validGameMode(player.getGameMode())) {
            player.setFlying(false);
            player.setAllowFlight(false);
        }
    }

    private DoubleJumpRegion regionAt(Location location) {
        for (DoubleJumpRegion region : regions) {
            if (region.contains(location)) {
                return region;
            }
        }
        return null;
    }

    private void createRegion(Player player, String id) {
        if (!REGION_ID.matcher(id).matches()) {
            message(player, "invalid-id", Map.of());
            return;
        }
        if (!worldEditAvailable()) {
            message(player, "worldedit-missing", Map.of());
            return;
        }
        Selection selection = worldEditSelection(player);
        if (selection == null) {
            message(player, "selection-missing", Map.of());
            return;
        }
        String normalized = id.toLowerCase(Locale.ROOT);
        String path = "regions." + normalized;
        if (!updateConfig(
                List.of("regions"),
                candidate -> {
                    candidate.set(path + ".enabled", true);
                    candidate.set(path + ".world", selection.world());
                    candidate.set(path + ".min.x", selection.minX());
                    candidate.set(path + ".min.y", selection.minY());
                    candidate.set(path + ".min.z", selection.minZ());
                    candidate.set(path + ".max.x", selection.maxX());
                    candidate.set(path + ".max.y", selection.maxY());
                    candidate.set(path + ".max.z", selection.maxZ());
                })) {
            message(player, "save-failed", Map.of());
            return;
        }
        refreshOnlinePlayers();
        message(player, "created", Map.of("region", normalized));
    }

    private void deleteRegion(CommandSender sender, String id) {
        String normalized = id.toLowerCase(Locale.ROOT);
        if (!config.contains("regions." + normalized)) {
            message(sender, "not-found", Map.of("region", normalized));
            return;
        }
        if (!updateConfig(
                List.of("regions"),
                candidate -> candidate.set(
                        "regions." + normalized,
                        null))) {
            message(sender, "save-failed", Map.of());
            return;
        }
        refreshOnlinePlayers();
        message(sender, "deleted", Map.of("region", normalized));
    }

    private void listRegions(CommandSender sender) {
        message(sender, "list-header", Map.of("count", String.valueOf(regions.size())));
        for (DoubleJumpRegion region : regions) {
            message(sender, "list-entry", Map.of("region", region.id(), "world", region.world()));
        }
    }

    private boolean worldEditAvailable() {
        return plugin.getServer().getPluginManager().isPluginEnabled("FastAsyncWorldEdit")
                || plugin.getServer().getPluginManager().isPluginEnabled("WorldEdit");
    }

    private Selection worldEditSelection(Player player) {
        try {
            com.sk89q.worldedit.entity.Player actor = BukkitAdapter.adapt(player);
            LocalSession session = WorldEdit.getInstance().getSessionManager().get(actor);
            Region region = session.getSelection(actor.getWorld());
            BlockVector3 min = region.getMinimumPoint();
            BlockVector3 max = region.getMaximumPoint();
            World world = BukkitAdapter.adapt(region.getWorld());
            String worldName = world == null ? player.getWorld().getName() : world.getName();
            return new Selection(worldName, min.x(), min.y(), min.z(), max.x(), max.y(), max.z());
        } catch (IncompleteRegionException | RuntimeException | LinkageError exception) {
            return null;
        }
    }

    private void publishActiveConfig() {
        this.config = configLoader.active();
        this.regions = loadRegions();
        this.tiers = loadTiers();
        this.moduleEnabled = config.getBoolean("enabled", true);
        this.usePermission = config.getString("use-permission", "shotzokcore.doublejump.use");
    }

    private void initializeConfig() {
        try {
            configLoader.loadInitialValidated(
                    WorldTravelConfigValidation::doubleJump);
            publishActiveConfig();
            logConfigMutation();
        } catch (IOException exception) {
            plugin.getLogger().severe(
                    "Could not initialize double-jump.yml: "
                            + exception.getMessage());
            throw new IllegalStateException(
                    "Could not initialize double-jump.yml.",
                    exception);
        }
    }

    private boolean reloadConfigSafely() {
        OwnerConfigLoader.ReloadResult<YamlConfiguration> result =
                configLoader.reloadValidated(
                        WorldTravelConfigValidation::doubleJump);
        if (!result.accepted()) {
            return false;
        }
        publishActiveConfig();
        logConfigMutation();
        return true;
    }

    private List<DoubleJumpRegion> loadRegions() {
        ConfigurationSection section = config.getConfigurationSection("regions");
        if (section == null) {
            return List.of();
        }
        List<DoubleJumpRegion> loaded = new ArrayList<>();
        for (String id : section.getKeys(false)) {
            String path = "regions." + id;
            if (!config.getBoolean(path + ".enabled", true)) {
                continue;
            }
            String world = config.getString(path + ".world", "");
            if (world.isBlank()) {
                plugin.getLogger().warning("Skipping double-jump region '" + id + "' because its world is missing.");
                continue;
            }
            loaded.add(new DoubleJumpRegion(
                    id,
                    world,
                    config.getInt(path + ".min.x"),
                    config.getInt(path + ".min.y"),
                    config.getInt(path + ".min.z"),
                    config.getInt(path + ".max.x"),
                    config.getInt(path + ".max.y"),
                    config.getInt(path + ".max.z")));
        }
        loaded.sort(Comparator.comparing(DoubleJumpRegion::id, String.CASE_INSENSITIVE_ORDER));
        return List.copyOf(loaded);
    }

    private List<DoubleJumpTier> loadTiers() {
        ConfigurationSection section = config.getConfigurationSection("tiers");
        if (section == null) {
            return List.of();
        }
        List<DoubleJumpTier> loaded = new ArrayList<>();
        for (String id : section.getKeys(false)) {
            String path = "tiers." + id;
            if (!config.getBoolean(path + ".enabled", true)) {
                continue;
            }
            loaded.add(new DoubleJumpTier(
                    id,
                    config.getString(path + ".permission", ""),
                    config.getInt(path + ".priority", 0),
                    config.getDouble(path + ".forward-strength", 1.1D),
                    config.getDouble(path + ".upward-strength", 0.65D)));
        }
        loaded.sort(Comparator.comparingInt(DoubleJumpTier::priority).reversed()
                .thenComparing(DoubleJumpTier::id, String.CASE_INSENSITIVE_ORDER));
        return List.copyOf(loaded);
    }

    private void playEffects(Player player) {
        if (config.getBoolean("effects.sound.enabled", true)) {
            String soundName = config.getString("effects.sound.sound", "ENTITY_BREEZE_JUMP");
            try {
                Sound sound = com.shotzok.core.sound.ConfiguredSoundAdapter.byName(soundName);
                player.playSound(player.getLocation(), sound,
                        (float) config.getDouble("effects.sound.volume", 0.8D),
                        (float) config.getDouble("effects.sound.pitch", 1.15D));
            } catch (IllegalArgumentException exception) {
                plugin.getLogger().warning("Invalid double-jump sound: " + soundName);
            }
        }
        if (config.getBoolean("effects.particles.enabled", true)) {
            String particleName = config.getString("effects.particles.particle", "CLOUD");
            try {
                Particle particle = Particle.valueOf(particleName);
                player.getWorld().spawnParticle(
                        particle,
                        player.getLocation().add(0.0D, 0.15D, 0.0D),
                        Math.max(0, config.getInt("effects.particles.count", 12)),
                        0.25D,
                        0.08D,
                        0.25D,
                        0.02D);
            } catch (IllegalArgumentException exception) {
                plugin.getLogger().warning("Invalid double-jump particle: " + particleName);
            }
        }
    }

    private boolean updateConfig(
            Collection<String> sections,
            OwnerConfigLoader.ConfigMutation mutation
    ) {
        try {
            configLoader.updateTopLevelSectionsValidated(
                    sections,
                    mutation,
                    WorldTravelConfigValidation::doubleJump);
            publishActiveConfig();
            return true;
        } catch (IOException exception) {
            plugin.getLogger().severe("Could not save double-jump.yml: " + exception.getMessage());
            return false;
        }
    }

    private void logConfigMutation() {
        if (configLoader.lastLoadMutated()) {
            plugin.getLogger().info(
                    "Updated double-jump.yml with missing default options.");
        }
    }

    private void message(CommandSender sender, String key, Map<String, String> replacements) {
        String raw = config.getString("messages." + key, key);
        if (raw == null || raw.isBlank()) {
            return;
        }
        sender.sendMessage(ConfigText.parse(
                config.getString("messages.prefix", "") + raw,
                replacements));
    }

    private List<String> matches(String input, List<String> options) {
        String prefix = input == null ? "" : input.toLowerCase(Locale.ROOT);
        return options.stream()
                .filter(option -> option.toLowerCase(Locale.ROOT).startsWith(prefix))
                .toList();
    }

    private boolean changedBlock(Location from, Location to) {
        return from.getWorld() == null
                || to.getWorld() == null
                || !from.getWorld().equals(to.getWorld())
                || from.getBlockX() != to.getBlockX()
                || from.getBlockY() != to.getBlockY()
                || from.getBlockZ() != to.getBlockZ();
    }

    private Component component(String value) {
        return ConfigText.parse(value == null ? "" : value);
    }

    private record Selection(String world, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
    }
}
