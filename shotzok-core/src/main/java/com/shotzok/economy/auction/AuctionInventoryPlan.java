package com.shotzok.economy.auction;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

public final class AuctionInventoryPlan {
    private final List<Change> changes;

    private AuctionInventoryPlan(List<Change> changes) {
        this.changes = List.copyOf(changes);
    }

    public static AuctionInventoryPlan create(PlayerInventory inventory, ItemStack delivered) {
        Objects.requireNonNull(inventory, "inventory");
        Objects.requireNonNull(delivered, "delivered");
        if (delivered.getType().isAir() || delivered.getAmount() < 1) {
            throw new IllegalArgumentException("Auction delivery item is empty.");
        }
        ItemStack[] storage = inventory.getStorageContents();
        int remaining = delivered.getAmount();
        List<Change> changes = new ArrayList<>();
        for (int slot = 0; slot < storage.length && remaining > 0; slot++) {
            ItemStack existing = storage[slot];
            if (existing != null && !existing.getType().isAir()
                    && existing.isSimilar(delivered)) {
                int capacity = Math.max(0, existing.getMaxStackSize() - existing.getAmount());
                if (capacity > 0) {
                    int moved = Math.min(capacity, remaining);
                    ItemStack replacement = existing.clone();
                    replacement.setAmount(existing.getAmount() + moved);
                    changes.add(new Change(slot, replacement));
                    remaining -= moved;
                }
            }
        }
        for (int slot = 0; slot < storage.length && remaining > 0; slot++) {
            ItemStack existing = storage[slot];
            if (existing == null || existing.getType().isAir()) {
                int moved = Math.min(delivered.getMaxStackSize(), remaining);
                ItemStack replacement = delivered.clone();
                replacement.setAmount(moved);
                changes.add(new Change(slot, replacement));
                remaining -= moved;
            }
        }
        return remaining == 0 ? new AuctionInventoryPlan(changes) : null;
    }

    public void apply(PlayerInventory inventory) {
        Objects.requireNonNull(inventory, "inventory");
        for (Change change : changes) {
            inventory.setItem(change.slot(), change.item().clone());
        }
    }

    private record Change(int slot, ItemStack item) {
    }
}
