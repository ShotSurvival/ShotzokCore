package com.shotzok.keyshop;

/** Optional armor-trim selection for a directly issued Keyshop gear item. */
public record KeyShopArmorTrimSpec(String pattern, String material) {
    private static final KeyShopArmorTrimSpec NONE =
            new KeyShopArmorTrimSpec("", "");

    public KeyShopArmorTrimSpec {
        pattern = pattern == null ? "" : pattern.trim();
        material = material == null ? "" : material.trim();
    }

    public static KeyShopArmorTrimSpec none() {
        return NONE;
    }

    public boolean configured() {
        return !pattern.isEmpty() || !material.isEmpty();
    }
}
