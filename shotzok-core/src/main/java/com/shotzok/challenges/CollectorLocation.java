package com.shotzok.challenges;

import org.bukkit.Location;
import org.bukkit.block.Block;

record CollectorLocation(String world, int x, int y, int z) {
    static CollectorLocation of(Block block) {
        return new CollectorLocation(block.getWorld().getName(), block.getX(), block.getY(), block.getZ());
    }

    static CollectorLocation of(Location location) {
        return new CollectorLocation(location.getWorld().getName(), location.getBlockX(), location.getBlockY(), location.getBlockZ());
    }

    String serialized() {
        return world + ";" + x + ";" + y + ";" + z;
    }

    static CollectorLocation parse(String input) {
        if (input == null) {
            return null;
        }
        String[] parts = input.split(";", 4);
        if (parts.length != 4) {
            return null;
        }
        try {
            return new CollectorLocation(parts[0], Integer.parseInt(parts[1]), Integer.parseInt(parts[2]), Integer.parseInt(parts[3]));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }
}
