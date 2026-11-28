package com.shotzok.keyshop;

import org.bukkit.inventory.ItemStack;

/** Pure capacity preflight for single-slot, event-free Keyshop item delivery. */
final class KeyShopDeliveryPlanner {
    private KeyShopDeliveryPlanner() {
    }

    static int deliverySlot(
            ItemStack[] storage,
            int inventoryMaximumStack,
            ItemStack reward
    ) {
        if (storage == null
                || reward == null
                || reward.getType().isAir()
                || reward.getAmount() < 1
                || inventoryMaximumStack < 1) {
            return -1;
        }
        int rewardLimit = Math.min(inventoryMaximumStack, reward.getMaxStackSize());
        if (reward.getAmount() > rewardLimit) {
            return -1;
        }
        for (int slot = 0; slot < storage.length; slot++) {
            ItemStack current = storage[slot];
            if (current == null || current.getType().isAir() || !current.isSimilar(reward)) {
                continue;
            }
            int limit = Math.min(inventoryMaximumStack, current.getMaxStackSize());
            if (current.getAmount() >= 0
                    && (long) current.getAmount() + reward.getAmount() <= limit) {
                return slot;
            }
        }
        for (int slot = 0; slot < storage.length; slot++) {
            ItemStack current = storage[slot];
            if (current == null || current.getType().isAir()) {
                return slot;
            }
        }
        return -1;
    }
}
