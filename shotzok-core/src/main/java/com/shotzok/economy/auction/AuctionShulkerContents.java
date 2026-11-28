package com.shotzok.economy.auction;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.bukkit.block.ShulkerBox;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;

final class AuctionShulkerContents {
    private static final int SHULKER_SIZE = 27;

    private AuctionShulkerContents() {
    }

    static Optional<List<ItemStack>> read(ItemStack item) {
        if (!(item.getItemMeta() instanceof BlockStateMeta meta)
                || !(meta.getBlockState() instanceof ShulkerBox shulker)) {
            return Optional.empty();
        }
        ItemStack[] contents = shulker.getInventory().getContents();
        List<ItemStack> safe = new ArrayList<>(SHULKER_SIZE);
        for (int slot = 0; slot < Math.min(contents.length, SHULKER_SIZE); slot++) {
            ItemStack content = contents[slot];
            safe.add(content == null ? null : content.clone());
        }
        while (safe.size() < SHULKER_SIZE) {
            safe.add(null);
        }
        return Optional.of(java.util.Collections.unmodifiableList(safe));
    }
}
