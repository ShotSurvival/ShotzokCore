package com.shotzok.economy.sell;

import java.util.List;
import java.util.Objects;
import org.bukkit.Material;

public record SellHistoryConfig(
        String title,
        String usage,
        String receiptName,
        List<String> receiptLore,
        Material multipleItemsMaterial,
        int previousSlot,
        SellHistoryButton previous,
        int refreshSlot,
        SellHistoryButton refresh,
        int nextSlot,
        SellHistoryButton next,
        int backSlot,
        SellHistoryButton back,
        int emptySlot,
        SellHistoryButton empty,
        SellHistorySounds sounds
) {
    public SellHistoryConfig {
        title = Objects.requireNonNull(title, "title");
        usage = Objects.requireNonNull(usage, "usage");
        receiptName = Objects.requireNonNull(receiptName, "receiptName");
        receiptLore = List.copyOf(Objects.requireNonNull(receiptLore, "receiptLore"));
        Objects.requireNonNull(multipleItemsMaterial, "multipleItemsMaterial");
        Objects.requireNonNull(previous, "previous");
        Objects.requireNonNull(refresh, "refresh");
        Objects.requireNonNull(next, "next");
        Objects.requireNonNull(back, "back");
        Objects.requireNonNull(empty, "empty");
        Objects.requireNonNull(sounds, "sounds");
        for (int slot : List.of(previousSlot, refreshSlot, nextSlot, backSlot, emptySlot)) {
            if (slot < 0 || slot >= 54) {
                throw new IllegalArgumentException("Sell history slot is outside its inventory.");
            }
        }
    }
}
