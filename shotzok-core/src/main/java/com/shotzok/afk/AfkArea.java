package com.shotzok.afk;

import org.bukkit.Location;

record AfkArea(
        String id,
        String world,
        int minX,
        int minY,
        int minZ,
        int maxX,
        int maxY,
        int maxZ
) {
    AfkArea {
        if (id == null || id.isBlank() || world == null || world.isBlank()) {
            throw new IllegalArgumentException("An AFK area requires an ID and world.");
        }
        int originalMinX = minX;
        int originalMinY = minY;
        int originalMinZ = minZ;
        minX = Math.min(originalMinX, maxX);
        minY = Math.min(originalMinY, maxY);
        minZ = Math.min(originalMinZ, maxZ);
        maxX = Math.max(originalMinX, maxX);
        maxY = Math.max(originalMinY, maxY);
        maxZ = Math.max(originalMinZ, maxZ);
    }

    boolean contains(Location location) {
        return location != null
                && location.getWorld() != null
                && world.equals(location.getWorld().getName())
                && contains(location.getBlockX(), location.getBlockY(), location.getBlockZ());
    }

    boolean contains(String worldName, int x, int y, int z) {
        return world.equals(worldName) && contains(x, y, z);
    }

    private boolean contains(int x, int y, int z) {
        return x >= minX && x <= maxX
                && y >= minY && y <= maxY
                && z >= minZ && z <= maxZ;
    }
}
