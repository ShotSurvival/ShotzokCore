package com.shotzok.economy.shop;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class MoneyShopInventoryTest {
    @BeforeAll static void setup() { PaperRegistryTestBootstrap.install(); }

    @Test void purchaseMergesWithVanillaStackAndLeavesInputUntouched() {
        ItemStack existing = stack(Material.OBSIDIAN, 60, 64, true);
        ItemStack[] before = {existing, null};
        ItemStack[] after = MoneyShopInventory.plan(before, stack(Material.OBSIDIAN, 1, 64, true), 8, 64).orElseThrow();
        assertEquals(64, after[0].getAmount());
        assertEquals(4, after[1].getAmount());
        assertEquals(60, existing.getAmount());
        assertNull(before[1]);
    }

    @Test void sixtyFourPearlsSplitIntoFourLegalStacks() {
        var vanilla = stack(Material.ENDER_PEARL, 1, 16, true);
        var after = MoneyShopInventory.plan(new ItemStack[4], vanilla, 64, 64).orElseThrow();
        assertTrue(Arrays.stream(after).allMatch(item -> item.getAmount() == 16));
        assertTrue(MoneyShopInventory.plan(new ItemStack[3], vanilla, 64, 64).isEmpty());
    }

    @Test void shulkersNeverGainArtificialStackability() {
        var vanilla = stack(Material.SHULKER_BOX, 1, 1, true);
        assertTrue(MoneyShopInventory.plan(new ItemStack[36], vanilla, 64, 64).isEmpty());
        var after = MoneyShopInventory.plan(new ItemStack[36], vanilla, 32, 64).orElseThrow();
        assertEquals(32, Arrays.stream(after).filter(item -> item != null && item.getAmount() == 1).count());
    }

    @Test void namedOrTaggedExistingItemsNeverMergeOrGetOverwritten() {
        var custom = stack(Material.OBSIDIAN, 1, 64, false);
        var vanilla = stack(Material.OBSIDIAN, 1, 64, true);
        assertTrue(MoneyShopInventory.plan(new ItemStack[] {custom}, vanilla, 1, 64).isEmpty());
        var after = MoneyShopInventory.plan(new ItemStack[] {custom, null}, vanilla, 64, 64).orElseThrow();
        assertEquals(1, after[0].getAmount());
        assertEquals(64, after[1].getAmount());
        assertEquals(1, custom.getAmount());
    }

    private static ItemStack stack(Material material, int quantity, int maximum, boolean vanilla) {
        ItemStack result = mock(ItemStack.class);
        AtomicInteger amount = new AtomicInteger(quantity);
        when(result.getType()).thenReturn(material);
        when(result.getAmount()).thenAnswer(ignored -> amount.get());
        when(result.getMaxStackSize()).thenReturn(maximum);
        doAnswer(invocation -> { amount.set(invocation.getArgument(0)); return null; }).when(result).setAmount(anyInt());
        when(result.isSimilar(any())).thenAnswer(invocation -> vanilla && ((ItemStack) invocation.getArgument(0)).getType() == material);
        when(result.clone()).thenAnswer(ignored -> stack(material, amount.get(), maximum, vanilla));
        return result;
    }
}
