package com.shotzok.challenges;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

class CollectorStackMergerTest {
    private static final List<Material> COLLECTOR_MATERIALS = List.of(
            Material.CARROT,
            Material.WHEAT,
            Material.SUGAR_CANE,
            Material.BAMBOO,
            Material.SEA_PICKLE,
            Material.SWEET_BERRIES,
            Material.COBBLESTONE,
            Material.BASALT,
            Material.STONE,
            Material.DIRT,
            Material.NETHERRACK);

    @Test
    void consolidatesProcessedItemsIntoNormalFullStacks() {
        ItemStack[] contents = new ItemStack[9];
        contents[0] = stack(Material.COBBLESTONE, 63);
        contents[1] = stack(Material.COBBLESTONE, 1);
        contents[2] = stack(Material.COBBLESTONE, 1);
        contents[3] = stack(Material.DIRT, 1);

        CollectorStackMerger.mergeProcessed(contents, Set.of(1, 2), 64);

        assertEquals(64, contents[0].getAmount());
        assertEquals(1, contents[1].getAmount());
        assertNull(contents[2]);
        assertEquals(1, contents[3].getAmount());
    }

    @Test
    void doesNotRearrangeUnrelatedItemsWithoutAProcessedStack() {
        ItemStack[] contents = new ItemStack[9];
        contents[0] = stack(Material.COBBLESTONE, 32);
        contents[1] = stack(Material.COBBLESTONE, 16);

        CollectorStackMerger.mergeProcessed(contents, Set.of(), 64);

        assertEquals(32, contents[0].getAmount());
        assertEquals(16, contents[1].getAmount());
    }

    @Test
    void consolidatesEveryConfiguredCollectorMaterial() {
        for (Material material : COLLECTOR_MATERIALS) {
            ItemStack[] contents = new ItemStack[9];
            contents[0] = stack(material, 63);
            contents[1] = stack(material, 1);

            CollectorStackMerger.mergeProcessed(contents, Set.of(1), 64);

            assertEquals(64, contents[0].getAmount(), material.name());
            assertNull(contents[1], material.name());
        }
    }

    private ItemStack stack(Material material, int initialAmount) {
        ItemStack stack = mock(ItemStack.class);
        AtomicInteger amount = new AtomicInteger(initialAmount);
        when(stack.getType()).thenReturn(material);
        when(stack.getAmount()).thenAnswer(ignored -> amount.get());
        when(stack.getMaxStackSize()).thenReturn(64);
        when(stack.isSimilar(any(ItemStack.class))).thenAnswer(invocation ->
                ((ItemStack) invocation.getArgument(0)).getType() == material);
        doAnswer(invocation -> {
            amount.set(invocation.getArgument(0));
            return null;
        }).when(stack).setAmount(anyInt());
        return stack;
    }
}
