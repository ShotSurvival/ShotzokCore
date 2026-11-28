package com.shotzok.challenges;

import java.util.List;
import org.bukkit.inventory.ItemStack;

final class ChallengeInventoryConsolidator {
    private ChallengeInventoryConsolidator() {
    }

    static void consolidate(ItemStack[] storage, List<ItemStack> cleanedExamples) {
        if (storage == null || cleanedExamples == null || cleanedExamples.isEmpty()) {
            return;
        }
        for (int targetIndex = 0; targetIndex < storage.length; targetIndex++) {
            ItemStack target = storage[targetIndex];
            if (target == null || !matchesAny(target, cleanedExamples)) {
                continue;
            }
            int capacity = target.getMaxStackSize() - target.getAmount();
            for (int sourceIndex = targetIndex + 1; capacity > 0 && sourceIndex < storage.length; sourceIndex++) {
                ItemStack source = storage[sourceIndex];
                if (source == null || !target.isSimilar(source)) {
                    continue;
                }
                int moved = Math.min(capacity, source.getAmount());
                target.setAmount(target.getAmount() + moved);
                source.setAmount(source.getAmount() - moved);
                capacity -= moved;
                if (source.getAmount() <= 0) {
                    storage[sourceIndex] = null;
                }
            }
        }
    }

    private static boolean matchesAny(ItemStack stack, List<ItemStack> examples) {
        return examples.stream().anyMatch(stack::isSimilar);
    }
}
