package com.shotzok.keyshop;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class KeyShopDeliveryCapacityTest {
    @BeforeAll
    static void installPaperRegistry() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void choosesOneExistingStackThatCanAcceptTheWholeReward() {
        ItemStack reward = stack(Material.GOLDEN_APPLE, 8, 64);
        ItemStack partial = stack(Material.GOLDEN_APPLE, 50, 64);
        when(partial.isSimilar(reward)).thenReturn(true);

        assertEquals(
                1,
                KeyShopDeliveryPlanner.deliverySlot(
                        new ItemStack[] {
                                stack(Material.STONE, 64, 64),
                                partial
                        },
                        64,
                        reward));
    }

    @Test
    void choosesAnEmptyStorageSlotBeforeCharging() {
        ItemStack reward = stack(Material.NETHERITE_SWORD, 1, 1);

        assertEquals(
                1,
                KeyShopDeliveryPlanner.deliverySlot(
                        new ItemStack[] {
                                stack(Material.STONE, 64, 64),
                                null
                        },
                        64,
                        reward));
    }

    @Test
    void rejectsAFullInventoryWithoutOneDeterministicDeliverySlot() {
        ItemStack reward = stack(Material.GOLDEN_APPLE, 8, 64);
        ItemStack first = stack(Material.GOLDEN_APPLE, 60, 64);
        ItemStack second = stack(Material.GOLDEN_APPLE, 60, 64);
        when(first.isSimilar(reward)).thenReturn(true);
        when(second.isSimilar(reward)).thenReturn(true);

        assertEquals(
                -1,
                KeyShopDeliveryPlanner.deliverySlot(
                        new ItemStack[] {first, second},
                        64,
                        reward));
    }

    @Test
    void rejectsARewardLargerThanItsEffectiveStackLimit() {
        ItemStack reward = stack(Material.NETHERITE_SWORD, 2, 1);

        assertEquals(
                -1,
                KeyShopDeliveryPlanner.deliverySlot(
                        new ItemStack[] {null},
                        64,
                        reward));
    }

    private static ItemStack stack(Material material, int amount, int maximum) {
        ItemStack stack = mock(ItemStack.class);
        when(stack.getType()).thenReturn(material);
        when(stack.getAmount()).thenReturn(amount);
        when(stack.getMaxStackSize()).thenReturn(maximum);
        return stack;
    }
}
