package com.shotzok.core;

import java.util.ArrayDeque;
import java.util.function.Supplier;
import org.bukkit.Location;
import org.bukkit.PortalType;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPortalEvent;

/** Changes the native portal destination, retaining entity identity, contents and passengers. */
final class EndEntityExit implements Listener {
    static final String ROOT = "end-entity-exit";
    private final ShotzokCorePlugin plugin;
    private final Supplier<YamlConfiguration> config;

    EndEntityExit(ShotzokCorePlugin plugin, Supplier<YamlConfiguration> config) {
        this.plugin = plugin;
        this.config = config;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPortal(EntityPortalEvent event) {
        if (event.isCancelled() || event.getPortalType() != PortalType.ENDER
                || event.getFrom().getWorld() == null
                || event.getFrom().getWorld().getEnvironment() != World.Environment.THE_END
                || !config.get().getBoolean(ROOT + ".enabled", false)
                || carriesPlayer(event.getEntity())) return;
        // Never turn an attempted crossing into/out of an event world into a permitted route.
        if (plugin.isEventWorld(event.getFrom().getWorld().getName())
                || (event.getTo() != null && event.getTo().getWorld() != null
                && plugin.isEventWorld(event.getTo().getWorld().getName()))) {
            event.setCancelled(true);
            return;
        }
        Location destination = destination();
        if (destination == null) {
            // An enabled but unavailable destination must not silently fall back to public spawn.
            event.setCancelled(true);
            return;
        }
        event.setTo(destination);
    }

    Location destination() {
        var cfg = config.get();
        String path = ROOT + ".location";
        String name = cfg.getString(path + ".world", "");
        World world = name.isBlank() ? null : plugin.getServer().getWorld(name);
        if (world == null || !cfg.contains(path + ".x")) return null;
        Location location = new Location(world, cfg.getDouble(path + ".x"), cfg.getDouble(path + ".y"),
                cfg.getDouble(path + ".z"), (float) cfg.getDouble(path + ".yaw"), (float) cfg.getDouble(path + ".pitch"));
        return valid(location) ? location : null;
    }

    boolean valid(Location location) {
        World world = location.getWorld();
        return world != null && world.getEnvironment() == World.Environment.NORMAL
                && !plugin.isEventWorld(world.getName())
                && Double.isFinite(location.getX()) && Double.isFinite(location.getY()) && Double.isFinite(location.getZ())
                && Float.isFinite(location.getYaw()) && Float.isFinite(location.getPitch())
                && location.getY() >= world.getMinHeight() && location.getY() < world.getMaxHeight()
                && world.getWorldBorder().isInside(location);
    }

    private static boolean carriesPlayer(Entity entity) {
        var remaining = new ArrayDeque<Entity>();
        remaining.add(entity);
        while (!remaining.isEmpty()) {
            Entity current = remaining.removeFirst();
            if (current instanceof Player) return true;
            remaining.addAll(current.getPassengers());
        }
        return false;
    }
}
