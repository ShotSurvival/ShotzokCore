package com.shotzok.economy.sell.projection;

import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.shotzok.economy.sell.SellClientReservationView;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Client-only masking for reserved player inventory slots in an open sell menu.
 */
final class SellInventoryMask {
    private SellInventoryMask() {
    }

    static List<ItemStack> windowItems(
            List<ItemStack> source,
            int windowId,
            SellClientReservationView view
    ) {
        Objects.requireNonNull(source, "source");
        if (view == null || windowId <= 0 || view.reservedPlayerSlots().isEmpty()) {
            return source;
        }
        int requiredSize = view.topInventorySize() + 36;
        if (source.size() < requiredSize) {
            return source;
        }
        List<ItemStack> masked = new ArrayList<>(source);
        for (int playerSlot : view.reservedPlayerSlots()) {
            masked.set(containerSlot(view.topInventorySize(), playerSlot), ItemStack.EMPTY);
        }
        return masked;
    }

    static ItemStack containerSlot(
            ItemStack source,
            int windowId,
            int slot,
            SellClientReservationView view
    ) {
        if (view != null
                && windowId > 0
                && view.reservedPlayerSlots().stream().anyMatch(
                        playerSlot -> containerSlot(
                                view.topInventorySize(),
                                playerSlot) == slot)) {
            return ItemStack.EMPTY;
        }
        return source;
    }

    static ItemStack playerInventorySlot(
            ItemStack source,
            int slot,
            SellClientReservationView view
    ) {
        if (view != null && view.reservedPlayerSlots().contains(slot)) {
            return ItemStack.EMPTY;
        }
        return source;
    }

    static int containerSlot(int topInventorySize, int playerSlot) {
        if (playerSlot < 0 || playerSlot >= 36) {
            throw new IllegalArgumentException("Invalid player inventory slot.");
        }
        return playerSlot < 9
                ? topInventorySize + 27 + playerSlot
                : topInventorySize + playerSlot - 9;
    }
}
