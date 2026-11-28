package com.shotzok.doublejump;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.bukkit.Location;
import org.bukkit.World;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class DoubleJumpRegionTest {
    @Test
    void includesCuboidBoundariesAndRejectsOtherWorlds() {
        World world = Mockito.mock(World.class);
        Mockito.when(world.getName()).thenReturn("spawn");
        World other = Mockito.mock(World.class);
        Mockito.when(other.getName()).thenReturn("world");
        DoubleJumpRegion region = new DoubleJumpRegion("spawn", "spawn", 0, 60, 0, 10, 80, 10);

        assertTrue(region.contains(new Location(world, 0, 60, 0)));
        assertTrue(region.contains(new Location(world, 10.99, 80.99, 10.99)));
        assertFalse(region.contains(new Location(world, 11, 70, 5)));
        assertFalse(region.contains(new Location(other, 5, 70, 5)));
    }
}
