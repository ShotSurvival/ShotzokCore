package com.shotzok.challenges;

import java.util.HashSet;
import java.util.Set;
import org.bukkit.inventory.ItemStack;

final class CollectorStackMerger {
    private CollectorStackMerger() {
    }

    static void mergeProcessed(ItemStack[] contents, Set<Integer> processedSlots, int inventoryMaximum) {
        Set<Integer> handled = new HashSet<>();
        for (int processedSlot : processedSlots.stream().sorted().toList()) {
            if (processedSlot < 0 || processedSlot >= contents.length || handled.contains(processedSlot)) {
                continue;
            }
            ItemStack representative = contents[processedSlot];
            if (representative == null || representative.getType() == org.bukkit.Material.AIR) {
                continue;
            }
            Set<Integer> matchingSlots = new java.util.TreeSet<>();
            int total = 0;
            for (int slot = 0; slot < contents.length; slot++) {
                ItemStack candidate = contents[slot];
                if (candidate != null && candidate.isSimilar(representative)) {
                    matchingSlots.add(slot);
                    total += candidate.getAmount();
                }
            }
            int maximum = Math.max(1, Math.min(inventoryMaximum, representative.getMaxStackSize()));
            int remaining = total;
            for (int slot : matchingSlots) {
                ItemStack stack = contents[slot];
                if (remaining <= 0) {
                    contents[slot] = null;
                } else {
                    int amount = Math.min(maximum, remaining);
                    stack.setAmount(amount);
                    remaining -= amount;
                }
                handled.add(slot);
            }
        }
    }
}
