package com.shotzok.economy.shop;

import java.util.Optional;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

/** Full-fit planning on clones only. Issued stacks are exact vanilla commodities. */
public final class MoneyShopInventory {
    private MoneyShopInventory() { }

    public static Optional<ItemStack[]> plan(ItemStack[] storage, Material material, int quantity, int inventoryMax) {
        return plan(storage, new ItemStack(material), quantity, inventoryMax);
    }

    static Optional<ItemStack[]> plan(ItemStack[] storage, ItemStack vanilla, int quantity, int inventoryMax) {
        ShopQuantity.require(quantity);
        int max = Math.min(inventoryMax, vanilla.getMaxStackSize());
        if (max < 1) {
            return Optional.empty();
        }
        ItemStack[] result = new ItemStack[storage.length];
        for (int i = 0; i < storage.length; i++) {
            result[i] = storage[i] == null ? null : storage[i].clone();
        }
        int remaining = quantity;
        // Fill existing matching stacks first. Names, lore and PDC must also match.
        for (ItemStack stack : result) {
            if (remaining == 0) break;
            if (stack != null && stack.isSimilar(vanilla) && stack.getAmount() > 0 && stack.getAmount() < max) {
                int add = Math.min(remaining, max - stack.getAmount());
                stack.setAmount(stack.getAmount() + add);
                remaining -= add;
            }
        }
        for (int i = 0; i < result.length && remaining > 0; i++) {
            if (result[i] == null || result[i].getType().isAir()) {
                int add = Math.min(remaining, max);
                result[i] = vanilla.clone();
                result[i].setAmount(add);
                remaining -= add;
            }
        }
        return remaining == 0 ? Optional.of(result) : Optional.empty();
    }
}
