package com.shotzok.economy.worth;

public enum WorthCategory {
    ALL,
    BLOCKS,
    TOOLS,
    FOOD,
    COMBAT,
    POTIONS,
    BOOKS,
    INGREDIENTS,
    UTILITIES;

    WorthCategory next() {
        WorthCategory[] values = values();
        return values[(ordinal() + 1) % values.length];
    }
}
