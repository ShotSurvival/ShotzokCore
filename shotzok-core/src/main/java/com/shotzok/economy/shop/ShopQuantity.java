package com.shotzok.economy.shop;

/** Shared purchase limits, with the original 1..64 envelope retained for durable recovery. */
public final class ShopQuantity {
    public static final int MIN = 1;
    public static final int MAX = 64;

    private ShopQuantity() { }

    public static int maximum(String material) {
        return "ENDER_PEARL".equals(material) ? 16 : MAX;
    }

    /** New purchases/previews obey the current product limit; old journals do not change. */
    public static int requirePurchase(String material, int amount) {
        return require(amount, maximum(material));
    }

    public static int require(int amount) {
        return require(amount, MAX);
    }

    private static int require(int amount, int maximum) {
        if (amount < MIN || amount > maximum) {
            throw new IllegalArgumentException("Shop quantity must be between 1 and " + maximum + ".");
        }
        return amount;
    }

    public static boolean canAdjust(int amount, int delta) {
        return canAdjust(amount, delta, MAX);
    }

    public static boolean canAdjust(String material, int amount, int delta) {
        return canAdjust(amount, delta, maximum(material));
    }

    /** Shared plus/minus behavior for economy menus with their own quantity limit. */
    public static boolean canAdjust(int amount, int delta, int maximum) {
        require(amount, maximum);
        return delta > 0 ? amount < maximum : delta < 0 && (long) amount + delta >= MIN;
    }

    public static int adjust(int amount, int delta) {
        return adjust(amount, delta, MAX);
    }

    public static int adjust(String material, int amount, int delta) {
        return adjust(amount, delta, maximum(material));
    }

    public static int adjust(int amount, int delta, int maximum) {
        return canAdjust(amount, delta, maximum) ? (int) Math.min(maximum, (long) amount + delta) : amount;
    }
}
