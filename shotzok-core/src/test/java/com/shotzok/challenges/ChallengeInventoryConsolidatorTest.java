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
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

class ChallengeInventoryConsolidatorTest {
    @Test
    void mergesCleanedCropsWithoutTouchingOtherItems() {
        ItemStack first = stack(1);
        ItemStack carrot = stack(5);
        ItemStack second = stack(32);
        ItemStack third = stack(40);
        ItemStack example = stack(1);
        Set<ItemStack> wheat = Set.of(first, second, third, example);
        for (ItemStack stack : wheat) {
            when(stack.isSimilar(any(ItemStack.class))).thenAnswer(call -> wheat.contains(call.getArgument(0)));
        }
        when(carrot.isSimilar(any(ItemStack.class))).thenReturn(false);
        ItemStack[] storage = {first, carrot, second, third};

        ChallengeInventoryConsolidator.consolidate(storage, List.of(example));

        assertEquals(64, storage[0].getAmount());
        assertEquals(5, storage[1].getAmount());
        assertNull(storage[2]);
        assertEquals(9, storage[3].getAmount());
    }

    private ItemStack stack(int initialAmount) {
        ItemStack stack = mock(ItemStack.class);
        AtomicInteger amount = new AtomicInteger(initialAmount);
        when(stack.getAmount()).thenAnswer(ignored -> amount.get());
        when(stack.getMaxStackSize()).thenReturn(64);
        doAnswer(call -> {
            amount.set(call.getArgument(0));
            return null;
        }).when(stack).setAmount(anyInt());
        return stack;
    }
}
