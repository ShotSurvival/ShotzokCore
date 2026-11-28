package com.shotzok.core;

import java.util.Objects;
import org.bukkit.Location;
import org.bukkit.World;

record RtpPortalDefinition(
        String id,
        String sourceWorld,
        int minimumX,
        int minimumY,
        int minimumZ,
        int maximumX,
        int maximumY,
        int maximumZ,
        String permission,
        RtpTargetProfile target
) {
    RtpPortalDefinition {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(sourceWorld, "sourceWorld");
        Objects.requireNonNull(permission, "permission");
        Objects.requireNonNull(target, "target");
        if (id.isBlank() || sourceWorld.isBlank() || id.length() > 64
                || sourceWorld.length() > 128 || permission.length() > 128) {
            throw new IllegalArgumentException("Invalid RTP portal definition.");
        }
    }

    boolean contains(Location location) {
        World world = location.getWorld();
        if (world == null || !world.getName().equalsIgnoreCase(sourceWorld)) {
            return false;
        }
        int x = location.getBlockX();
        int y = location.getBlockY();
        int z = location.getBlockZ();
        return x >= Math.min(minimumX, maximumX)
                && x <= Math.max(minimumX, maximumX)
                && y >= Math.min(minimumY, maximumY)
                && y <= Math.max(minimumY, maximumY)
                && z >= Math.min(minimumZ, maximumZ)
                && z <= Math.max(minimumZ, maximumZ);
    }
}
