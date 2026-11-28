package com.shotzok.challenges;

import org.bukkit.Material;
import org.bukkit.inventory.ItemFactory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

final class ChallengeItemMetaCleaner {
    private ChallengeItemMetaCleaner() {
    }

    static void apply(ItemStack stack, ItemMeta cleaned, ItemFactory itemFactory) {
        Material material = stack.getType();
        ItemMeta defaultMeta = itemFactory.getItemMeta(material);
        stack.setItemMeta(itemFactory.equals(cleaned, defaultMeta) ? null : cleaned);
    }
}
