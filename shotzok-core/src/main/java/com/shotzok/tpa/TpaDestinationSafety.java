package com.shotzok.tpa;

import java.util.EnumSet;
import java.util.Set;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Waterlogged;

final class TpaDestinationSafety {
    private static final Set<Material> HAZARDS = EnumSet.of(
            Material.FIRE,
            Material.SOUL_FIRE,
            Material.CAMPFIRE,
            Material.SOUL_CAMPFIRE,
            Material.MAGMA_BLOCK,
            Material.CACTUS,
            Material.SWEET_BERRY_BUSH,
            Material.WITHER_ROSE,
            Material.POWDER_SNOW,
            Material.POINTED_DRIPSTONE,
            Material.END_PORTAL,
            Material.NETHER_PORTAL
    );
    private static final Set<BlockFace> HORIZONTAL = EnumSet.of(
            BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST);

    private TpaDestinationSafety() {
    }

    static Result assess(Location destination, int voidScanDepth) {
        World world = destination == null ? null : destination.getWorld();
        if (world == null) {
            return Result.unsafeResult("unknown");
        }
        Block feet = destination.getBlock();
        Block head = feet.getRelative(BlockFace.UP);
        Block floor = feet.getRelative(BlockFace.DOWN);
        boolean lava = isLava(feet) || isLava(head) || isLava(floor);
        boolean water = isWater(feet) || isWater(head) || isWater(floor);
        boolean hazard = hazardous(feet) || hazardous(head) || hazardous(floor);
        boolean bodyBlocked = !feet.isPassable() || !head.isPassable();
        boolean supported = supports(floor);
        boolean supportBelow = supported || hasSupportBelow(floor, world.getMinHeight(), voidScanDepth);
        boolean exit = HORIZONTAL.stream().anyMatch(face -> clearColumn(feet.getRelative(face)));
        return classify(new Snapshot(lava, water, hazard, bodyBlocked, supported, supportBelow, exit));
    }

    static Result classify(Snapshot snapshot) {
        if (snapshot.lava()) return Result.unsafeResult("lava");
        if (snapshot.water()) return Result.unsafeResult("water");
        if (snapshot.hazard()) return Result.unsafeResult("hazard");
        if (snapshot.bodyBlocked()) return Result.unsafeResult("blocked");
        if (!snapshot.supported()) return Result.unsafeResult(snapshot.supportBelow() ? "air" : "void");
        if (!snapshot.exit()) return Result.unsafeResult("cramped");
        return Result.safeResult();
    }

    private static boolean clearColumn(Block feet) {
        return feet.isPassable() && feet.getRelative(BlockFace.UP).isPassable()
                && !isWater(feet) && !isWater(feet.getRelative(BlockFace.UP))
                && !isLava(feet) && !isLava(feet.getRelative(BlockFace.UP));
    }

    private static boolean hasSupportBelow(Block floor, int minHeight, int requestedDepth) {
        int depth = Math.max(1, Math.min(256, requestedDepth));
        Block current = floor;
        for (int checked = 0; checked < depth && current.getY() >= minHeight; checked++) {
            if (supports(current)) {
                return true;
            }
            current = current.getRelative(BlockFace.DOWN);
        }
        return false;
    }

    private static boolean supports(Block block) {
        return block.getType().isSolid() && !HAZARDS.contains(block.getType());
    }

    private static boolean hazardous(Block block) {
        return HAZARDS.contains(block.getType());
    }

    private static boolean isLava(Block block) {
        return block.getType() == Material.LAVA;
    }

    private static boolean isWater(Block block) {
        if (block.getType() == Material.WATER) {
            return true;
        }
        return block.getBlockData() instanceof Waterlogged waterlogged && waterlogged.isWaterlogged();
    }

    record Snapshot(
            boolean lava,
            boolean water,
            boolean hazard,
            boolean bodyBlocked,
            boolean supported,
            boolean supportBelow,
            boolean exit
    ) {
    }

    record Result(boolean safe, String reasonKey) {
        static Result safeResult() {
            return new Result(true, "safe");
        }

        static Result unsafeResult(String reasonKey) {
            return new Result(false, reasonKey);
        }
    }
}
