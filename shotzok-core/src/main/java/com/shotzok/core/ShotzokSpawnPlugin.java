package com.shotzok.core;

import com.shotzok.core.text.ConfigText;
import io.papermc.paper.event.player.AsyncPlayerSpawnLocationEvent;
import java.io.IOException;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;

public final class ShotzokSpawnPlugin implements Listener {

    private final ShotzokCorePlugin plugin;
    private final OwnerConfigLoader configLoader;
    private YamlConfiguration config;
    private volatile Location initialSpawnLocation;
    private volatile boolean firstJoinSpawnEnabled;
    private final Map<UUID, PendingTeleport> pendingTeleports = new HashMap<>();
    private final Map<UUID, Long> teleportCooldowns = new HashMap<>();
    private final DestinationTeleport teleports;
    private final EndEntityExit entityExit;
    private static final Map<String, String> ENTITY_EXIT_MESSAGES = Map.of(
            "usage", "&eStand at the Overworld landing spot and use /spawn entityexit set. Use /spawn entityexit disable to restore vanilla routing.",
            "set", "&aEnd exit destination saved. Mobs, items and empty vehicles now land here.",
            "disabled", "&eCustom End entity exit disabled; vanilla world-spawn routing restored.",
            "invalid", "&cChoose a location inside an Overworld border, outside event worlds.",
            "save-failed", "&cCould not save the End exit destination. The previous setting is still active.");

    public ShotzokSpawnPlugin(ShotzokCorePlugin plugin) {
        this.plugin = plugin;
        this.teleports = new DestinationTeleport(plugin);
        this.entityExit = new EndEntityExit(plugin, () -> config);
        this.configLoader = new OwnerConfigLoader(
                plugin,
                OwnerConfigProfile.SPAWN);
    }

    public void onEnable() {
        initializeConfig();
        refreshInitialSpawnLocation();
        getServer().getPluginManager().registerEvents(this, plugin);
        getServer().getPluginManager().registerEvents(entityExit, plugin);
    }

    public void onDisable() {
        for (PendingTeleport pending : pendingTeleports.values()) {
            pending.cancel();
        }
        pendingTeleports.clear();
    }

    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length > 0 && args[0].equalsIgnoreCase("entityexit")) return entityExitCommand(sender, args);
        if (args.length > 0 && args[0].equalsIgnoreCase("reload")) {
            if (!sender.hasPermission("shotzokspawn.reload")) {
                message(sender, "no-permission");
                return true;
            }
            if (!reloadConfigSafely()) {
                return true;
            }
            refreshInitialSpawnLocation();
            message(sender, "reloaded");
            return true;
        }
        if (args.length > 0 && args[0].equalsIgnoreCase("set")) {
            if (!(sender instanceof Player player)) {
                message(sender, "player-only");
                return true;
            }
            if (!player.hasPermission("shotzokspawn.set")) {
                message(player, "no-permission");
                return true;
            }
            if (setSpawn(player.getLocation())) {
                message(player, "spawn-set");
            }
            return true;
        }
        if (!(sender instanceof Player player)) {
            message(sender, "player-only");
            return true;
        }
        if (!player.hasPermission("shotzokspawn.use")) {
            message(player, "no-permission");
            return true;
        }
        teleportToSpawn(player);
        return true;
    }

    public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 2 && args[0].equalsIgnoreCase("entityexit") && sender.hasPermission("shotzokspawn.set")) {
            return List.of("set", "disable").stream().filter(value -> value.startsWith(args[1].toLowerCase(java.util.Locale.ROOT))).toList();
        }
        if (args.length != 1) {
            return List.of();
        }
        String prefix = args[0].toLowerCase(java.util.Locale.ROOT);
        var choices = new java.util.ArrayList<String>();
        if (sender.hasPermission("shotzokspawn.set")) choices.addAll(List.of("set", "entityexit"));
        if (sender.hasPermission("shotzokspawn.reload")) choices.add("reload");
        return choices.stream().filter(value -> value.startsWith(prefix)).toList();
    }

    private boolean entityExitCommand(CommandSender sender, String[] args) {
        if (!sender.hasPermission("shotzokspawn.set")) { message(sender, "no-permission"); return true; }
        String action = args.length == 2 ? args[1].toLowerCase(java.util.Locale.ROOT) : "";
        if (!action.equals("set") && !action.equals("disable")) { entityExitMessage(sender, "usage"); return true; }
        Location location = null;
        if (action.equals("set")) {
            if (!(sender instanceof Player player)) { message(sender, "player-only"); return true; }
            location = player.getLocation();
            if (!entityExit.valid(location)) { entityExitMessage(sender, "invalid"); return true; }
        }
        Location destination = location;
        try {
            configLoader.updateTopLevelSectionsValidated(List.of(EndEntityExit.ROOT), candidate -> {
                candidate.set(EndEntityExit.ROOT + ".enabled", action.equals("set"));
                if (destination != null) {
                    String path = EndEntityExit.ROOT + ".location";
                    candidate.set(path + ".world", destination.getWorld().getName());
                    candidate.set(path + ".x", destination.getX()); candidate.set(path + ".y", destination.getY());
                    candidate.set(path + ".z", destination.getZ()); candidate.set(path + ".yaw", destination.getYaw());
                    candidate.set(path + ".pitch", destination.getPitch());
                }
            }, WorldTravelConfigValidation::spawn);
            config = configLoader.active();
            entityExitMessage(sender, action.equals("set") ? "set" : "disabled");
        } catch (IOException exception) {
            getLogger().warning("Could not save End entity exit: " + exception.getMessage());
            entityExitMessage(sender, "save-failed");
        }
        return true;
    }

    private void entityExitMessage(CommandSender sender, String key) {
        String text = config.getString(EndEntityExit.ROOT + ".messages." + key, ENTITY_EXIT_MESSAGES.get(key));
        if (text != null && !text.isBlank()) sender.sendMessage(ConfigText.parse(text));
    }

    private void teleportToSpawn(Player player) {
        Location destination = spawnLocation();
        if (destination == null || destination.getWorld() == null) {
            message(player, "missing-world");
            return;
        }
        startTeleport(player, destination);
    }

    private void startTeleport(Player player, Location destination) {
        UUID uuid = player.getUniqueId();
        if (pendingTeleports.containsKey(uuid) || teleports.inFlight(uuid)) {
            actionBar(player, "teleport-already-pending");
            return;
        }
        long now = System.currentTimeMillis();
        long cooldownUntil = teleportCooldowns.getOrDefault(uuid, 0L);
        if (cooldownUntil > now) {
            actionBar(player, "teleport-cooldown", Map.of("seconds", String.valueOf(Math.max(1L, (cooldownUntil - now + 999L) / 1000L))));
            return;
        }
        int warmupSeconds = player.hasPermission(config.getString("teleport.bypass-warmup-permission", "shotzokspawn.teleport.instant"))
                ? 0
                : Math.max(0, config.getInt("teleport.warmup-seconds", 5));
        if (warmupSeconds <= 0) {
            completeTeleport(player, destination, null);
            return;
        }
        actionBar(player, "teleport-starting", Map.of("seconds", String.valueOf(warmupSeconds)));
        playSound(player, "teleport.sounds.countdown");
        Location start = player.getLocation();
        // The countdown hides the destination chunk load.
        DestinationTeleport.Preload preload = teleports.preload(destination);
        BukkitTask warmupTask = getServer().getScheduler().runTaskLater(plugin, () -> {
            pendingTeleports.remove(uuid);
            if (player.isOnline()) {
                completeTeleport(player, destination, preload);
            } else {
                preload.release();
            }
        }, warmupSeconds * 20L);
        BukkitTask countdownTask = warmupSeconds > 1 ? new BukkitRunnable() {
            private int seconds = warmupSeconds - 1;

            @Override
            public void run() {
                if (!pendingTeleports.containsKey(uuid) || !player.isOnline() || seconds <= 0) {
                    cancel();
                    return;
                }
                actionBar(player, "teleport-countdown", Map.of("seconds", String.valueOf(seconds)));
                playSound(player, "teleport.sounds.countdown");
                seconds--;
            }
        }.runTaskTimer(plugin, 20L, 20L) : null;
        pendingTeleports.put(uuid, new PendingTeleport(warmupTask, countdownTask, start, preload));
    }

    private void completeTeleport(Player player, Location destination, DestinationTeleport.Preload preload) {
        teleports.teleport(player, destination, preload, moved -> {
            if (!moved) {
                actionBar(player, "teleport-failed");
                return;
            }
            playSound(player, "teleport.sounds.success");
            int cooldownSeconds = teleportCooldownSeconds(player);
            if (cooldownSeconds > 0) {
                teleportCooldowns.put(player.getUniqueId(), System.currentTimeMillis() + cooldownSeconds * 1000L);
            }
            message(player, "teleporting");
        });
    }

    @EventHandler(ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        PendingTeleport pending = pendingTeleports.get(event.getPlayer().getUniqueId());
        if (pending == null || event.getTo() == null
                || !TeleportMovement.hasMovedOneBlock(pending.start(), event.getTo())) {
            return;
        }
        pending.cancel();
        pendingTeleports.remove(event.getPlayer().getUniqueId());
        playSound(event.getPlayer(), "teleport.sounds.cancel");
        actionBar(event.getPlayer(), "teleport-cancelled");
    }

    /**
     * Real damage cancels a spawn warmup, so /spawn cannot be used to escape a
     * fight. Uses the shared {@link TeleportMovement#damageCancelsWarmup} rule:
     * cancelled and zero-damage hits do not count.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof Player player)
                || !TeleportMovement.damageCancelsWarmup(event)
                || !config.getBoolean("teleport.cancel-on-damage", true)) {
            return;
        }
        PendingTeleport pending = pendingTeleports.remove(player.getUniqueId());
        if (pending == null) {
            return;
        }
        pending.cancel();
        playSound(player, "teleport.sounds.cancel");
        String raw = config.getString("messages.teleport-cancelled-damage",
                "&cTeleport cancelled because you took damage");
        if (raw != null && !raw.isBlank()) {
            player.sendActionBar(ConfigText.parse(raw, Map.of()));
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        teleports.forget(event.getPlayer().getUniqueId());
        PendingTeleport pending = pendingTeleports.remove(event.getPlayer().getUniqueId());
        if (pending != null) {
            pending.cancel();
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInitialSpawn(AsyncPlayerSpawnLocationEvent event) {
        if (!event.isNewPlayer() || !firstJoinSpawnEnabled) {
            return;
        }
        Location destination = initialSpawnLocation;
        if (destination != null && destination.getWorld() != null) {
            event.setSpawnLocation(destination.clone());
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onRespawn(PlayerRespawnEvent event) {
        if (event.getRespawnReason() != PlayerRespawnEvent.RespawnReason.DEATH || event.isBedSpawn() || event.isAnchorSpawn()) {
            return;
        }
        Location destination = spawnLocation();
        if (destination != null && destination.getWorld() != null) {
            event.setRespawnLocation(destination);
        }
    }

    private Location spawnLocation() {
        String worldName = config.getString("spawn.world", "");
        World world = worldName.isBlank() ? null : getServer().getWorld(worldName);
        if (world == null) {
            world = getServer().getWorlds().isEmpty() ? null : getServer().getWorlds().get(0);
        }
        if (world == null) {
            return null;
        }
        if (!config.contains("spawn.x")) {
            return world.getSpawnLocation();
        }
        return new Location(world, config.getDouble("spawn.x"), config.getDouble("spawn.y"), config.getDouble("spawn.z"), (float) config.getDouble("spawn.yaw"), (float) config.getDouble("spawn.pitch"));
    }

    private boolean setSpawn(Location location) {
        try {
            configLoader.updateTopLevelSectionsValidated(
                    List.of("spawn"),
                    candidate -> {
                        candidate.set(
                                "spawn.world",
                                location.getWorld() == null
                                        ? ""
                                        : location.getWorld().getName());
                        candidate.set("spawn.x", location.getX());
                        candidate.set("spawn.y", location.getY());
                        candidate.set("spawn.z", location.getZ());
                        candidate.set("spawn.yaw", location.getYaw());
                        candidate.set("spawn.pitch", location.getPitch());
                    },
                    WorldTravelConfigValidation::spawn);
            this.config = configLoader.active();
            refreshInitialSpawnLocation();
            return true;
        } catch (IOException exception) {
            getLogger().warning("Could not save spawn.yml: " + exception.getMessage());
            return false;
        }
    }

    private void refreshInitialSpawnLocation() {
        firstJoinSpawnEnabled = config.getBoolean("first-join-spawn.enabled", true);
        Location destination = spawnLocation();
        initialSpawnLocation = destination == null ? null : destination.clone();
    }

    private int teleportCooldownSeconds(Player player) {
        int defaultCooldown = Math.max(0, config.getInt("teleport.cooldown-seconds", 30));
        return config.getMapList("teleport.cooldown-permissions").stream()
                .filter(rule -> player.hasPermission(String.valueOf(rule.get("permission"))))
                .filter(rule -> rule.get("seconds") instanceof Number)
                .map(rule -> Math.max(0, ((Number) rule.get("seconds")).intValue()))
                .min(Comparator.naturalOrder())
                .orElse(defaultCooldown);
    }

    private void playSound(Player player, String path) {
        if (!config.getBoolean(path + ".enabled", true)) {
            return;
        }
        String soundName = config.getString(path + ".sound", "UI_BUTTON_CLICK");
        try {
            Sound sound = com.shotzok.core.sound.ConfiguredSoundAdapter.byName(soundName);
            player.playSound(player.getLocation(), sound, (float) config.getDouble(path + ".volume", 1.0D), (float) config.getDouble(path + ".pitch", 1.0D));
        } catch (IllegalArgumentException exception) {
            getLogger().warning("Invalid spawn sound in config at " + path + ".sound: " + soundName);
        }
    }

    private void message(CommandSender sender, String key) {
        String raw = config.getString("messages." + key, key);
        if (raw == null || raw.isBlank()) {
            return;
        }
        sender.sendMessage(legacy(config.getString("messages.prefix", "") + raw));
    }

    private void actionBar(Player player, String key) {
        actionBar(player, key, Map.of());
    }

    private void actionBar(Player player, String key, Map<String, String> replacements) {
        String raw = config.getString("messages." + key, key);
        if (raw == null || raw.isBlank()) {
            return;
        }
        player.sendActionBar(ConfigText.parse(raw, replacements));
    }

    private Component legacy(String input) {
        return ConfigText.parse(input == null ? "" : input)
                .decoration(TextDecoration.ITALIC, false);
    }

    private void initializeConfig() {
        try {
            this.config = configLoader.loadInitialValidated(
                    WorldTravelConfigValidation::spawn);
            logConfigMutation();
        } catch (IOException exception) {
            getLogger().severe(
                    "Could not initialize spawn.yml: "
                            + exception.getMessage());
            throw new IllegalStateException(
                    "Could not initialize spawn.yml.",
                    exception);
        }
    }

    private boolean reloadConfigSafely() {
        OwnerConfigLoader.ReloadResult<YamlConfiguration> result =
                configLoader.reloadValidated(WorldTravelConfigValidation::spawn);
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
                    "Updated spawn.yml with missing default options.");
        }
    }

    private Server getServer() {
        return plugin.getServer();
    }

    private Logger getLogger() {
        return plugin.getLogger();
    }

    private record PendingTeleport(
            BukkitTask warmupTask,
            BukkitTask countdownTask,
            Location start,
            DestinationTeleport.Preload preload
    ) {
        private void cancel() {
            warmupTask.cancel();
            if (countdownTask != null) {
                countdownTask.cancel();
            }
            preload.release();
        }
    }
}
