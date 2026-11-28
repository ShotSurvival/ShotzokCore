package com.shotzok.settings;

import com.destroystokyo.paper.event.entity.SlimeTargetLivingEntityEvent;
import io.papermc.paper.event.entity.WardenAngerChangeEvent;
import io.papermc.paper.event.player.AsyncChatEvent;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Phantom;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPotionEffectEvent;
import org.bukkit.event.entity.EntityTargetLivingEntityEvent;
import org.bukkit.event.entity.PigZombieAngerEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerAdvancementDoneEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.potion.PotionEffectType;

public final class SettingsListener implements Listener {
    private final ShotzokSettingsPlugin plugin;
    private final SettingsService settingsService;
    private final SettingsController settingsController;
    private SpawnPolicyConfig spawnPolicyConfig;

    public SettingsListener(ShotzokSettingsPlugin plugin, SettingsService settingsService, SettingsController settingsController) {
        this.plugin = plugin;
        this.settingsService = settingsService;
        this.settingsController = settingsController;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        plugin.rememberPlayer(player);
        // Ignore lists need no priming: SettingsService indexes all of them at
        // load, so the async chat thread never reads data.yml for them.
        // Prime the durable setting during the join event, but restore client
        // effects one tick later. The login effect sync can otherwise replace
        // an effect applied from inside PlayerJoinEvent.
        settingsService.get(player);
        Bukkit.getScheduler().runTaskLater(plugin.bukkitPlugin(), () -> {
            if (player.isOnline()) {
                SettingsEffects.apply(player, settingsService.get(player));
            }
        }, 1L);
        Bukkit.getScheduler().runTaskLater(plugin.bukkitPlugin(), () -> {
            if (player.isOnline()) {
                settingsController.applyScoreboardVisibility(
                        player, settingsService.get(player).scoreboard());
            }
        }, 5L);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onJoinMessage(PlayerJoinEvent event) {
        event.joinMessage(null);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onQuitMessage(PlayerQuitEvent event) {
        plugin.invalidateDialog(event.getPlayer().getUniqueId());
        event.quitMessage(null);
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        Bukkit.getScheduler().runTask(plugin.bukkitPlugin(), () -> SettingsEffects.apply(event.getPlayer(), settingsService.get(event.getPlayer())));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onNightVisionRemoved(EntityPotionEffectEvent event) {
        if (event.isCancelled() || !(event.getEntity() instanceof Player player)
                || event.getModifiedType() != PotionEffectType.NIGHT_VISION
                || (event.getAction() != EntityPotionEffectEvent.Action.REMOVED
                    && event.getAction() != EntityPotionEffectEvent.Action.CLEARED)
                || !settingsService.get(player).nightVision()) {
            return;
        }
        // Totems/milk clear several effects in one operation. Restore after that
        // operation finishes, and respect a preference changed in the meantime.
        Bukkit.getScheduler().runTaskLater(plugin.bukkitPlugin(), () -> {
            if (player.isOnline() && !player.isDead()
                    && settingsService.get(player).nightVision()
                    && !player.hasPotionEffect(PotionEffectType.NIGHT_VISION)) {
                SettingsEffects.applyNightVision(player, true);
            }
        }, 1L);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onAdvancementMessage(PlayerAdvancementDoneEvent event) {
        Component message = event.message();
        if (message == null) {
            return;
        }
        event.message(null);
        // A vanished player's advancement would announce that they are online.
        if (plugin.isVanished(event.getPlayer())) {
            return;
        }
        sendToEnabledViewers(message, MessageSetting.ADVANCEMENT);
    }

    /**
     * Settings owns the death broadcast, so it is also where hidden deaths are
     * dropped: a vanished player's death would reveal them, and managed event
     * worlds announce eliminations themselves. The Events module clears its
     * own death messages too, but at the same priority it may run after this
     * listener has already rebroadcast the vanilla line. Both checks are false
     * when their module is disabled.
     */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDeathMessage(PlayerDeathEvent event) {
        Component message = event.deathMessage();
        if (message == null) {
            return;
        }
        event.deathMessage(null);
        Player dead = event.getEntity();
        if (plugin.isVanished(dead) || plugin.inManagedEventWorld(dead)) {
            return;
        }
        sendToEnabledViewers(message, MessageSetting.DEATH);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onMobTarget(EntityTargetLivingEntityEvent event) {
        if (!(event.getTarget() instanceof Player player)) {
            return;
        }
        if (blocksTargeting(player, event.getEntity() instanceof Phantom, event.getEntity() instanceof Mob)) {
            event.setCancelled(true);
            if (event.getEntity() instanceof Mob mob) SettingsEffects.clearMobTarget(mob, player);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onSlimeTarget(SlimeTargetLivingEntityEvent event) {
        if (event.getTarget() instanceof Player player
                && blocksTargeting(player, false, true)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPigZombieAnger(PigZombieAngerEvent event) {
        if (event.getTarget() instanceof Player player
                && blocksTargeting(player, false, true)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onWardenAnger(WardenAngerChangeEvent event) {
        if (event.getTarget() instanceof Player player
                && blocksTargeting(player, false, true)) {
            event.setCancelled(true);
        }
    }

    /**
     * A vanished player is never a mob target, whatever their saved
     * preference; the preference itself is left untouched.
     */
    private boolean blocksTargeting(Player player, boolean phantom, boolean mob) {
        return (mob && plugin.isVanished(player))
                || MobTargetingPolicy.blocks(phantom, mob, settingsService.get(player));
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onMobDamage(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        Mob attackingMob = attackingMob(event);
        if (attackingMob != null
                && MobTargetingPolicy.blocks(
                        attackingMob instanceof Phantom,
                        true,
                        settingsService.get(player))) {
            event.setCancelled(true);
            SettingsEffects.clearMobTarget(attackingMob, player);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCreatureSpawn(CreatureSpawnEvent event) {
        SpawnPolicyConfig policy = spawnPolicyConfig();
        double radius = policy.radius();
        if (radius <= 0.0) {
            return;
        }

        Player nearestPlayer = nearestPlayer(event.getLocation(), radius * radius);
        if (nearestPlayer == null) {
            return;
        }

        boolean hostile = event.getEntity() instanceof Enemy;
        boolean spawningEnabled = settingsService.get(nearestPlayer).mobSpawning()
                && !plugin.vanishBlocksMobSpawning(nearestPlayer);
        if (MobSpawningPolicy.blocks(
                spawningEnabled,
                hostile,
                event.getSpawnReason().name(),
                policy.blockedReasons())) {
            event.setCancelled(true);
        }
    }

    /**
     * Runs on the async chat thread. {@code isIgnoring} reads only the
     * in-memory ignore index, and {@code get} reads {@code data.yml} only on a
     * cache miss and only under SettingsService's data lock.
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onChat(AsyncChatEvent event) {
        Player sender = event.getPlayer();
        if (!settingsService.get(sender).publicChat()) {
            event.setCancelled(true);
            plugin.getServer().getScheduler().runTask(plugin.bukkitPlugin(), () -> plugin.message(sender, "public-chat-disabled"));
            return;
        }

        event.viewers().removeIf(audience -> audience instanceof Player player
                && (!settingsService.get(player).publicChat()
                || settingsService.isIgnoring(player.getUniqueId(), sender.getUniqueId())));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        String message = event.getMessage();
        if (message.length() <= 1) {
            return;
        }

        Player sender = event.getPlayer();
        String[] parts = message.substring(1).split("\\s+");
        if (parts.length == 0) {
            return;
        }

        String command = commandName(parts[0]);
        if (isConfigured("private-messages.reply-commands", command)) {
            if (!settingsService.get(sender).privateMessages()) {
                event.setCancelled(true);
                plugin.message(sender, "private-messages-disabled");
            }
            return;
        }

        if (!isConfigured("private-messages.target-commands", command) || parts.length < 2) {
            return;
        }

        if (!settingsService.get(sender).privateMessages()) {
            event.setCancelled(true);
            plugin.message(sender, "private-messages-disabled");
            return;
        }

        Player target = onlinePlayer(parts[1]);
        if (target != null && (!settingsService.get(target).privateMessages()
                || settingsService.isIgnoring(
                        target.getUniqueId(), sender.getUniqueId()))) {
            event.setCancelled(true);
            plugin.message(sender, "target-private-messages-disabled");
        }
    }

    private boolean isConfigured(String path, String command) {
        return plugin.getConfig().getStringList(path).stream()
                .map(this::commandName)
                .anyMatch(command::equals);
    }

    private String commandName(String input) {
        String command = input == null ? "" : input.trim().toLowerCase(Locale.ROOT);
        int colon = command.indexOf(':');
        return colon >= 0 ? command.substring(colon + 1) : command;
    }

    private Player onlinePlayer(String name) {
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player.getName().equalsIgnoreCase(name)) {
                return player;
            }
        }
        return null;
    }

    private Mob attackingMob(EntityDamageEvent event) {
        // Paper attributes indirect attacks to their owner. Fangs, clouds and dragon
        // parts are not themselves Mob/Projectile instances; the damage source is authoritative.
        var source = event.getDamageSource();
        if (source != null && source.getCausingEntity() instanceof Mob mob) return mob;
        if (source != null && source.getCausingEntity() instanceof Player) return null;
        if (source != null && source.getDirectEntity() instanceof Mob mob) return mob;
        if (!(event instanceof EntityDamageByEntityEvent byEntity)) return null;
        if (byEntity.getDamager() instanceof Mob mob) {
            return mob;
        }
        if (byEntity.getDamager() instanceof Projectile projectile
                && projectile.getShooter() instanceof Mob mob) {
            return mob;
        }
        return null;
    }

    private Player nearestPlayer(Location location, double maximumDistanceSquared) {
        Player nearest = null;
        double nearestDistanceSquared = maximumDistanceSquared;
        for (Player player : location.getWorld().getPlayers()) {
            double distanceSquared = player.getLocation().distanceSquared(location);
            if (distanceSquared <= nearestDistanceSquared) {
                nearest = player;
                nearestDistanceSquared = distanceSquared;
            }
        }
        return nearest;
    }

    private SpawnPolicyConfig spawnPolicyConfig() {
        YamlConfiguration source = plugin.getConfig();
        SpawnPolicyConfig cached = spawnPolicyConfig;
        if (cached != null && cached.source() == source) {
            return cached;
        }
        String path = "settings.mob-spawning";
        Set<String> reasons = new HashSet<>();
        for (String reason : source.getStringList(path + ".spawn-reasons")) {
            reasons.add(reason.toUpperCase(Locale.ROOT));
        }
        if (reasons.isEmpty()) {
            reasons.add("NATURAL");
            reasons.add("PATROL");
            reasons.add("REINFORCEMENTS");
        }
        SpawnPolicyConfig loaded = new SpawnPolicyConfig(
                source,
                Math.max(0.0, source.getDouble(path + ".radius", 32.0)),
                Set.copyOf(reasons));
        spawnPolicyConfig = loaded;
        return loaded;
    }

    private void sendToEnabledViewers(Component message, MessageSetting setting) {
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            PlayerSettings settings = settingsService.get(viewer);
            if (setting.enabled(settings)) {
                viewer.sendMessage(message);
            }
        }
    }

    private enum MessageSetting {
        DEATH {
            @Override
            boolean enabled(PlayerSettings settings) {
                return settings.deathMessages();
            }
        },
        ADVANCEMENT {
            @Override
            boolean enabled(PlayerSettings settings) {
                return settings.advancementMessages();
            }
        };

        abstract boolean enabled(PlayerSettings settings);
    }

    private record SpawnPolicyConfig(
            YamlConfiguration source,
            double radius,
            Set<String> blockedReasons
    ) {
    }
}
