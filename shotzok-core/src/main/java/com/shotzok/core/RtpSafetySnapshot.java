package com.shotzok.core;

import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import org.bukkit.Material;
import org.bukkit.block.Block;

record RtpSafetySnapshot(
        int configuredMinimumY,
        boolean avoidLeaves,
        Set<Material> unsafeGround,
        Predicate<Material> solidGround
) {
    RtpSafetySnapshot(
            int configuredMinimumY,
            boolean avoidLeaves,
            Set<Material> unsafeGround
    ) {
        this(configuredMinimumY, avoidLeaves, unsafeGround, Material::isSolid);
    }

    RtpSafetySnapshot {
        unsafeGround = Set.copyOf(Objects.requireNonNull(unsafeGround, "unsafeGround"));
        Objects.requireNonNull(solidGround, "solidGround");
    }

    int minimumTeleportY(int worldMinimumHeight, int targetMinimumY) {
        return RtpSafetyBounds.minimumTeleportY(
                worldMinimumHeight, targetMinimumY, configuredMinimumY);
    }

    boolean safe(Block ground, Block feet, Block head) {
        Material groundType = ground.getType();
        if (!solidGround.test(groundType) || unsafeGround.contains(groundType)) {
            return false;
        }
        if (avoidLeaves && groundType.name().endsWith("_LEAVES")) {
            return false;
        }
        return feet.isPassable() && head.isPassable()
                && !feet.isLiquid() && !head.isLiquid();
    }
}
