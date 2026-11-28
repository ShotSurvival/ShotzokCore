package com.shotzok.challenges;

import java.util.List;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

final class ForcedAutomaticDropPolicy {
    private ForcedAutomaticDropPolicy() {
    }

    static boolean hasMatchingDrop(List<ItemStack> drops, Material expectedMaterial) {
        if (expectedMaterial == null || expectedMaterial == Material.AIR) {
            return false;
        }
        return drops.stream()
                .anyMatch(stack -> stack != null
                        && stack.getType() == expectedMaterial
                        && stack.getAmount() > 0);
    }
}
