package com.shotzok.events;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;

record EventReturnLocation(String worldName, double x, double y, double z, float yaw, float pitch) {
    static EventReturnLocation from(Location location) {
        String world = location.getWorld() == null ? "" : location.getWorld().getName();
        return new EventReturnLocation(world, location.getX(), location.getY(), location.getZ(),
                location.getYaw(), location.getPitch());
    }

    Location resolve() {
        World world = Bukkit.getWorld(worldName);
        if (world != null) return new Location(world, x, y, z, yaw, pitch);
        return Bukkit.getWorlds().isEmpty() ? null : Bukkit.getWorlds().getFirst().getSpawnLocation();
    }
}
