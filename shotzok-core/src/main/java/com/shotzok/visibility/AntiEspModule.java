package com.shotzok.visibility;

import com.shotzok.core.ShotzokCorePlugin;
import io.papermc.paper.event.player.PlayerTrackEntityEvent;
import io.papermc.paper.event.player.PlayerUntrackEntityEvent;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.scheduler.BukkitTask;

public final class AntiEspModule implements Listener {
    private record Refresh(UUID world, int x, int z) {}
    private record Distance(int original, int applied) {}
    private final ShotzokCorePlugin plugin;
    private final Map<UUID, AntiEspViewer> viewers = new ConcurrentHashMap<>();
    private final Set<Refresh> refreshes = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Set<UUID>> tracked = new HashMap<>();
    private final Map<UUID, Set<UUID>> hidden = new HashMap<>();
    private final Map<UUID, Distance> distances = new HashMap<>();
    // The viewer each player's sent chunks were last reconciled against.
    private final Map<UUID, AntiEspViewer> reconciled = new HashMap<>();
    private final Location scratch = new Location(null, 0D, 0D, 0D);
    private AntiEspConfig config;
    private AntiEspPacketBridge packets;
    private BukkitTask task;
    private int tick;

    public AntiEspModule(ShotzokCorePlugin plugin, AntiEspConfig config) {
        this.plugin = plugin;
        this.config = config;
    }

    public void enable() {
        Bukkit.getPluginManager().registerEvents(this, plugin);
        if (Bukkit.getPluginManager().isPluginEnabled("packetevents")) {
            try {
                packets = (AntiEspPacketBridge) Class.forName("com.shotzok.visibility.PacketAntiEspBridge")
                        .getConstructor(ShotzokCorePlugin.class, AntiEspModule.class).newInstance(plugin, this);
            } catch (ReflectiveOperationException | LinkageError | RuntimeException exception) {
                plugin.getLogger().log(Level.SEVERE, "Anti-ESP terrain adapter could not start.", exception);
            }
        }
        if (packets == null && config.enabled()) plugin.getLogger().warning(
                "Anti-ESP terrain masking needs PacketEvents 2.13. Entity hiding and the underground view cap remain active.");
        for (Player player : Bukkit.getOnlinePlayers()) seed(player);
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 1L, 1L);
        plugin.getLogger().info("Anti-ESP: " + (config.enabled() ? "enabled" : "disabled")
                + "; terrain adapter=" + (packets != null) + ", reveal=" + config.revealDistance()
                + " blocks, underground view cap=" + config.maximumViewDistance() + " chunks.");
    }

    public void update(AntiEspConfig config) {
        this.config = config;
        for (Player player : Bukkit.getOnlinePlayers()) publish(player, player.getLocation());
        updateEntities();
    }

    public AntiEspViewer viewer(UUID player) { return viewers.get(player); }
    public void refresh(UUID world, int x, int z) { refreshes.add(new Refresh(world, x, z)); }

    private void seed(Player player) {
        publish(player, player.getLocation());
        int distance = Math.max(64, Math.max(player.getViewDistance(), player.getSendViewDistance()) * 16 + 16);
        Set<UUID> entities = tracked.computeIfAbsent(player.getUniqueId(), ignored -> new HashSet<>());
        for (Entity entity : player.getWorld().getNearbyEntities(player.getLocation(), distance,
                player.getWorld().getMaxHeight() - player.getWorld().getMinHeight(), distance)) {
            if (entity != player && entity.isVisibleByDefault()) entities.add(entity.getUniqueId());
        }
    }

    private void publish(Player player, Location location) { publish(player, location, true); }

    private void publish(Player player, Location location, boolean reconcile) {
        UUID uuid = player.getUniqueId();
        World world = location.getWorld();
        AntiEspViewer previous = viewers.get(uuid);
        // A per-move publish reuses the permission/world decision; the five-tick pass re-evaluates it.
        boolean protect = !reconcile && previous != null && previous.worldId().equals(world.getUID())
                ? previous.protectedView()
                : config.enabled() && !player.hasPermission(config.bypassPermission())
                        && !config.excludedWorlds().contains(world.getName());
        AntiEspViewer viewer = new AntiEspViewer(world.getUID(), world.getMinHeight(),
                world.getMaxHeight(), location.getX(), location.getY(), location.getZ(), protect, config.revealDistance());
        viewers.put(uuid, viewer);
        updateDistance(player, protect && location.getY() < config.viewBelowY());
        if (!reconcile || packets == null) return;
        AntiEspViewer last = reconciled.get(uuid);
        boolean sameView = last != null && last.worldId().equals(viewer.worldId());
        if (sameView && !last.masksTerrain() && viewer.masksTerrain()) {
            // Chunks sent while unmasked were neither decoded nor recorded, so resend the ones in view.
            queueVisibleChunks(player, location);
        } else if (sameView && last.masksTerrain() == viewer.masksTerrain()
                && last.revealDistance() == viewer.revealDistance() && last.sameBlockAs(viewer)) {
            return; // An idle viewer's masks cannot have changed; skip walking every sent chunk.
        }
        reconciled.put(uuid, viewer);
        packets.reconcile(uuid, viewer);
    }

    private void queueVisibleChunks(Player player, Location location) {
        int radius = Math.max(player.getViewDistance(), player.getSendViewDistance()) + 1;
        int centerX = location.getBlockX() >> 4, centerZ = location.getBlockZ() >> 4;
        UUID world = location.getWorld().getUID();
        for (int x = centerX - radius; x <= centerX + radius; x++) {
            for (int z = centerZ - radius; z <= centerZ + radius; z++) refresh(world, x, z);
        }
    }

    private void updateDistance(Player player, boolean cap) {
        UUID uuid = player.getUniqueId();
        Distance saved = distances.get(uuid);
        if (cap) {
            int current = player.getSendViewDistance();
            int desired = Math.min(config.maximumViewDistance(), current >= 2 ? current : config.maximumViewDistance());
            if (saved == null) saved = new Distance(current, desired);
            else if (current != saved.applied()) saved = new Distance(current, desired);
            if (current != desired) player.setSendViewDistance(desired);
            distances.put(uuid, new Distance(saved.original(), desired));
        } else if (saved != null) {
            // Preserve an intervening change made by another plugin or the administrator.
            if (player.getSendViewDistance() == saved.applied()) player.setSendViewDistance(saved.original());
            distances.remove(uuid);
        }
    }

    private void tick() {
        if (++tick % 5 == 0) {
            for (Player player : Bukkit.getOnlinePlayers()) publish(player, player.getLocation());
            updateEntities();
        }
        var iterator = refreshes.iterator();
        int budget = config.refreshChunksPerTick();
        while (budget-- > 0 && iterator.hasNext()) {
            Refresh refresh = iterator.next();
            iterator.remove();
            World world = Bukkit.getWorld(refresh.world());
            if (world != null && world.isChunkLoaded(refresh.x(), refresh.z())) world.refreshChunk(refresh.x(), refresh.z());
        }
    }

    private void updateEntities() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            AntiEspViewer viewer = viewers.get(player.getUniqueId());
            if (viewer == null) continue;
            Set<UUID> concealed = hidden.get(player.getUniqueId());
            // Nothing can be hidden for an unmasked viewer; it only needs a pass to release earlier hides.
            if (!viewer.masksTerrain() && (concealed == null || concealed.isEmpty())) continue;
            Set<UUID> entities = tracked.get(player.getUniqueId());
            if (entities == null || entities.isEmpty()) continue;
            int range = (Math.max(player.getViewDistance(), player.getSendViewDistance()) + 2) * 16;
            // Copied: a reveal retracks the player, whose untrack/track events edit this set.
            for (UUID id : Set.copyOf(entities)) {
                Entity entity = Bukkit.getEntity(id);
                if (entity == null || !entity.isValid() || !entity.getWorld().getUID().equals(viewer.worldId())) {
                    show(player, id, entity);
                    entities.remove(id);
                    continue;
                }
                Location location = entity.getLocation(scratch);
                if (hidden.getOrDefault(player.getUniqueId(), Set.of()).contains(id)
                        && (Math.abs(location.getX() - viewer.x()) > range || Math.abs(location.getZ() - viewer.z()) > range)) {
                    show(player, id, entity);
                    entities.remove(id);
                    continue;
                }
                if (viewer.hideEntity(location.getX(), location.getY(), location.getZ())) hide(player, entity);
                else show(player, id, entity);
            }
        }
    }

    private void hide(Player player, Entity entity) {
        Set<UUID> concealed = hidden.computeIfAbsent(player.getUniqueId(), ignored -> new HashSet<>());
        if (!concealed.add(entity.getUniqueId())) return;
        if (entity instanceof Player target) retrack(player, target);
        else player.hideEntity(plugin, entity);
    }

    private void show(Player player, UUID id, Entity entity) {
        Set<UUID> concealed = hidden.get(player.getUniqueId());
        if (concealed == null || !concealed.remove(id) || entity == null) return;
        if (entity instanceof Player target) retrack(player, target);
        else if (entity.isVisibleByDefault()) player.showEntity(plugin, entity);
    }

    /**
     * Players are never left Bukkit-hidden: that would unlist them from TAB and make canSee false
     * for /tpa, /pay and the mod panel. Hide-then-show drops the client entity and re-offers it to
     * the tracker, and onTrack cancels that offer while the target is concealed.
     */
    private void retrack(Player viewer, Player target) {
        // Vanish (same Bukkit owner) or another plugin already hides the target from this viewer.
        if (!viewer.canSee(target)) return;
        viewer.hidePlayer(plugin, target);
        viewer.showPlayer(plugin, target);
    }

    public boolean isHiding(UUID viewer, UUID target) { return hidden.getOrDefault(viewer, Set.of()).contains(target); }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onTrack(PlayerTrackEntityEvent event) {
        Player player = event.getPlayer();
        Entity entity = event.getEntity();
        // Private staff/UI displays must retain their explicit visibility grants.
        if (!entity.isVisibleByDefault()) return;
        tracked.computeIfAbsent(player.getUniqueId(), ignored -> new HashSet<>()).add(entity.getUniqueId());
        AntiEspViewer viewer = viewers.get(player.getUniqueId());
        if (viewer == null || !viewer.masksTerrain()) return;
        Location location = entity.getLocation();
        if (viewer.worldId().equals(entity.getWorld().getUID())
                && viewer.hideEntity(location.getX(), location.getY(), location.getZ())) {
            event.setCancelled(true);
            // Cancelling is the whole player hide; a retrack here would re-enter the tracker.
            if (entity instanceof Player) hidden.computeIfAbsent(player.getUniqueId(), ignored -> new HashSet<>()).add(entity.getUniqueId());
            else hide(player, entity);
        }
    }

    @EventHandler public void onUntrack(PlayerUntrackEntityEvent event) {
        UUID player = event.getPlayer().getUniqueId(), entity = event.getEntity().getUniqueId();
        if (!hidden.getOrDefault(player, Set.of()).contains(entity)) {
            Set<UUID> entities = tracked.get(player);
            if (entities != null) entities.remove(entity);
        }
    }
    @EventHandler(priority = EventPriority.MONITOR) public void onJoin(PlayerJoinEvent event) { seed(event.getPlayer()); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true) public void onMove(PlayerMoveEvent event) {
        if (event.getTo() != null && (event.getFrom().getBlockX() != event.getTo().getBlockX()
                || event.getFrom().getBlockY() != event.getTo().getBlockY() || event.getFrom().getBlockZ() != event.getTo().getBlockZ())) {
            // Reconcile walks every sent chunk and queues world-wide resends; the 5-tick pass catches up.
            publish(event.getPlayer(), event.getTo(), false);
        }
    }
    @EventHandler public void onWorldChange(PlayerChangedWorldEvent event) {
        release(event.getPlayer());
        seed(event.getPlayer());
    }
    @EventHandler public void onQuit(PlayerQuitEvent event) { release(event.getPlayer()); }

    private void release(Player player) {
        for (UUID id : Set.copyOf(hidden.getOrDefault(player.getUniqueId(), Set.of()))) show(player, id, Bukkit.getEntity(id));
        updateDistance(player, false);
        hidden.remove(player.getUniqueId());
        tracked.remove(player.getUniqueId());
        viewers.remove(player.getUniqueId());
        reconciled.remove(player.getUniqueId());
        if (packets != null) packets.forget(player.getUniqueId());
    }

    public void close() {
        if (task != null) task.cancel();
        if (packets != null) packets.close();
        for (Player player : Bukkit.getOnlinePlayers()) release(player);
        HandlerList.unregisterAll(this);
        refreshes.clear();
    }
}
