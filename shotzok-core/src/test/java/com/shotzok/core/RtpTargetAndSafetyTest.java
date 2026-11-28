package com.shotzok.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import java.util.Random;
import java.util.Set;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.bukkit.block.Block;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class RtpTargetAndSafetyTest {
    @BeforeAll
    static void bootstrap() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void samplerIsDeterministicUniformBoundedAndOverflowSafe() {
        RtpTargetProfile target = target(100, -200, 201, 65, 80);
        Random first = new Random(42L);
        Random second = new Random(42L);
        for (int index = 0; index < 10_000; index++) {
            RtpCoordinateSampler.Coordinate one = RtpCoordinateSampler.sample(target, first);
            RtpCoordinateSampler.Coordinate two = RtpCoordinateSampler.sample(target, second);
            assertEquals(one, two);
            assertTrue(one.x() >= target.minimumX());
            assertTrue(one.x() < target.minimumX() + target.targetSize());
            assertTrue(one.z() >= target.minimumZ());
            assertTrue(one.z() < target.minimumZ() + target.targetSize());
        }
        assertThrows(
                IllegalArgumentException.class,
                () -> target(Integer.MAX_VALUE, 0, 100, 65, 80));
        assertThrows(
                IllegalArgumentException.class,
                () -> target(0, 0, RtpTargetProfile.MAXIMUM_TARGET_SIZE + 1, 65, 80));
    }

    @Test
    void samplerExcludesConfiguredCenterRadiusAcrossWholeSquare() {
        RtpTargetProfile target = target(0, 0, 10_000, 65, 80, 4_000);
        Random random = new Random(91L);
        Set<Integer> quadrants = new java.util.HashSet<>();

        for (int index = 0; index < 20_000; index++) {
            RtpCoordinateSampler.Coordinate coordinate =
                    RtpCoordinateSampler.sample(target, random);
            long distanceSquared = (long) coordinate.x() * coordinate.x()
                    + (long) coordinate.z() * coordinate.z();
            assertTrue(distanceSquared >= 16_000_000L);
            quadrants.add((coordinate.x() < 0 ? 2 : 0)
                    + (coordinate.z() < 0 ? 1 : 0));
        }
        assertEquals(Set.of(0, 1, 2, 3), quadrants);
        assertThrows(IllegalArgumentException.class,
                () -> target(0, 0, 10_000, 65, 80, 5_001));
    }

    @Test
    void safeLocationHonorsBorderYBoundsGroundLiquidsAndLeaves() {
        World world = mock(World.class);
        WorldBorder border = mock(WorldBorder.class);
        when(world.getWorldBorder()).thenReturn(border);
        when(world.getMinHeight()).thenReturn(-64);
        when(world.getMaxHeight()).thenReturn(320);
        when(world.getHighestBlockYAt(1, 2, org.bukkit.HeightMap.WORLD_SURFACE)).thenReturn(64);
        when(border.isInside(org.mockito.ArgumentMatchers.any(Location.class)))
                .thenReturn(true);
        Block ground = block(Material.STONE, false, false);
        Block feet = block(Material.AIR, true, false);
        Block head = block(Material.AIR, true, false);
        when(world.getBlockAt(1, 64, 2)).thenReturn(ground);
        when(world.getBlockAt(1, 65, 2)).thenReturn(feet);
        when(world.getBlockAt(1, 66, 2)).thenReturn(head);
        RtpSafetySnapshot safety = new RtpSafetySnapshot(
                65,
                true,
                Set.of(Material.LAVA, Material.MAGMA_BLOCK),
                material -> material == Material.STONE
                        || material == Material.OAK_LEAVES);
        assertTrue(safety.safe(ground, feet, head));

        Location safe = RtpRequestCoordinator.safeLocation(
                world, target(0, 0, 10, 65, 318), safety, 1, 2);

        assertEquals(65, safe.getBlockY());
        org.mockito.Mockito.verify(world, org.mockito.Mockito.times(3)).getBlockAt(
                org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyInt(),
                org.mockito.ArgumentMatchers.anyInt());
        when(border.isInside(org.mockito.ArgumentMatchers.any(Location.class)))
                .thenReturn(false);
        assertNull(RtpRequestCoordinator.safeLocation(
                world, target(0, 0, 10, 65, 65), safety, 1, 2));

        when(border.isInside(org.mockito.ArgumentMatchers.any(Location.class)))
                .thenReturn(true);
        Block leaves = block(Material.OAK_LEAVES, false, false);
        when(world.getBlockAt(1, 64, 2)).thenReturn(leaves);
        assertNull(RtpRequestCoordinator.safeLocation(
                world, target(0, 0, 10, 65, 65), safety, 1, 2));
        when(world.getBlockAt(1, 64, 2)).thenReturn(ground);
        Block water = block(Material.WATER, true, true);
        when(world.getBlockAt(1, 65, 2)).thenReturn(water);
        assertNull(RtpRequestCoordinator.safeLocation(
                world, target(0, 0, 10, 65, 65), safety, 1, 2));
    }

    @Test
    void zeroExclusionIncludesBothSpawnAreaAndOuterSquare() {
        RtpTargetProfile target = target(0, 0, 10_000, 65, 80);
        Random random = new Random(19);
        int inner = 0;
        int outer = 0;
        for (int i = 0; i < 20_000; i++) {
            var point = RtpCoordinateSampler.sample(target, random);
            long radiusSquared = (long) point.x() * point.x() + (long) point.z() * point.z();
            if (radiusSquared < 16_000_000L) inner++;
            else outer++;
        }
        assertTrue(inner > 9_000 && inner < 11_000);
        assertTrue(outer > 9_000 && outer < 11_000);
    }

    @Test
    void impossibleYRangeReturnsNoSafeSpotWithoutBlockReads() {
        World world = mock(World.class);
        WorldBorder border = mock(WorldBorder.class);
        when(world.getWorldBorder()).thenReturn(border);
        when(border.isInside(org.mockito.ArgumentMatchers.any(Location.class)))
                .thenReturn(true);
        when(world.getMinHeight()).thenReturn(0);
        when(world.getMaxHeight()).thenReturn(64);

        assertNull(RtpRequestCoordinator.safeLocation(
                world,
                target(0, 0, 10, 65, 100),
                new RtpSafetySnapshot(65, true, Set.of()),
                0,
                0));
    }

    private static Block block(Material type, boolean passable, boolean liquid) {
        Block block = mock(Block.class);
        when(block.getType()).thenReturn(type);
        when(block.isPassable()).thenReturn(passable);
        when(block.isLiquid()).thenReturn(liquid);
        return block;
    }

    private static RtpTargetProfile target(
            int centerX,
            int centerZ,
            int size,
            int minimumY,
            int maximumY
    ) {
        return target(centerX, centerZ, size, minimumY, maximumY, 0);
    }

    private static RtpTargetProfile target(
            int centerX,
            int centerZ,
            int size,
            int minimumY,
            int maximumY,
            int minimumDistanceFromCenter
    ) {
        return new RtpTargetProfile(
                "test",
                "world",
                centerX,
                centerZ,
                size,
                minimumDistanceFromCenter,
                minimumY,
                maximumY,
                0,
                60,
                true);
    }
}
