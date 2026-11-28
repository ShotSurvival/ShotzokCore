package com.shotzok.economy.shop;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class ShopQuantityTest {
    @Test void materialLimitsApplyToEveryAdjustmentAndCannotBeExceeded() {
        for (String material : new String[] {"ENDER_PEARL", "OBSIDIAN", "SHULKER_BOX"}) {
            int maximum = material.equals("ENDER_PEARL") ? 16 : 64;
            assertEquals(maximum, ShopQuantity.maximum(material));
            for (int amount = 1; amount <= maximum; amount++) {
                for (int delta : new int[] {-32, -16, -8, -1, 0, 1, 8, 16, 32, Integer.MIN_VALUE, Integer.MAX_VALUE}) {
                    long desired = (long) amount + delta;
                    boolean allowed = delta > 0 ? amount < maximum : delta < 0 && desired >= 1;
                    assertEquals(allowed, ShopQuantity.canAdjust(material, amount, delta));
                    assertEquals(allowed ? (int) Math.min(maximum, desired) : amount,
                            ShopQuantity.adjust(material, amount, delta));
                }
            }
            assertThrows(IllegalArgumentException.class, () -> ShopQuantity.requirePurchase(material, 0));
            assertThrows(IllegalArgumentException.class, () -> ShopQuantity.requirePurchase(material, maximum + 1));
        }
        assertEquals(16, ShopQuantity.adjust("ENDER_PEARL", 1, 32));
        assertEquals(16, ShopQuantity.adjust("ENDER_PEARL", 9, 8));
        assertEquals(64, ShopQuantity.require(64), "Old recovery records retain their original envelope");
    }

    @Test void everyButtonAcrossEveryQuantityStaysWithinOneAnd64() {
        for (int amount = 1; amount <= 64; amount++) {
            for (int delta : new int[] {-32, -16, -8, -1, 0, 1, 8, 16, 32, Integer.MIN_VALUE, Integer.MAX_VALUE}) {
                long desired = (long) amount + delta;
                boolean allowed = delta > 0 ? amount < 64 : delta < 0 && desired >= 1;
                assertEquals(allowed, ShopQuantity.canAdjust(amount, delta));
                assertEquals(allowed ? (int) Math.min(64, desired) : amount, ShopQuantity.adjust(amount, delta));
            }
        }
    }

    @Test void minusButtonsOnlyAppearWhenTheyLeaveAtLeastOne() {
        assertFalse(ShopQuantity.canAdjust(1, -1));
        assertTrue(ShopQuantity.canAdjust(2, -1));
        assertFalse(ShopQuantity.canAdjust(8, -8));
        assertTrue(ShopQuantity.canAdjust(9, -8));
        assertEquals(9, ShopQuantity.adjust(1, 8));
        assertEquals(64, ShopQuantity.adjust(63, 1));
        assertFalse(ShopQuantity.canAdjust(64, 1));
    }

    @Test void everyPlusButtonRemainsAvailableBelow64AndCapsAt64() {
        for (int delta : new int[] {1, 8, 16, 32}) {
            assertTrue(ShopQuantity.canAdjust(33, delta));
            assertTrue(ShopQuantity.canAdjust(63, delta));
            assertFalse(ShopQuantity.canAdjust(64, delta));
        }
        assertEquals(49, ShopQuantity.adjust(33, 16));
        assertEquals(64, ShopQuantity.adjust(33, 32));
        assertEquals(64, ShopQuantity.adjust(44, 32));
        assertEquals(64, ShopQuantity.adjust(63, 32));
        assertEquals(64, ShopQuantity.adjust(1, Integer.MAX_VALUE));
    }
}
