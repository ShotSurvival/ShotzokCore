package com.shotzok.doublejump;

import org.bukkit.Location;

record DoubleJumpRegion(
        String id,
        String world,
        int minX,
        int minY,
        int minZ,
        int maxX,
        int maxY,
        int maxZ
) {
    boolean contains(Location location) {
        if (location == null
                || location.getWorld() == null
                || !world.equalsIgnoreCase(location.getWorld().getName())) {
            return false;
        }
        int x = location.getBlockX();
        int y = location.getBlockY();
        int z = location.getBlockZ();
        return x >= minX && x <= maxX
                && y >= minY && y <= maxY
                && z >= minZ && z <= maxZ;
    }
}
