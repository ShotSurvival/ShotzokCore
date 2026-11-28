package com.shotzok.challenges;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import org.bukkit.Material;
import org.bukkit.inventory.ItemFactory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.junit.jupiter.api.Test;

class ChallengeItemMetaCleanerTest {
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
    void removesMetadataThatMatchesTheVanillaDefaultForEveryCollectorMaterial() {
        for (Material material : COLLECTOR_MATERIALS) {
            ItemStack stack = mock(ItemStack.class);
            ItemMeta cleaned = mock(ItemMeta.class);
            ItemMeta defaultMeta = mock(ItemMeta.class);
            ItemFactory itemFactory = mock(ItemFactory.class);
            when(stack.getType()).thenReturn(material);
            when(itemFactory.getItemMeta(material)).thenReturn(defaultMeta);
            when(itemFactory.equals(cleaned, defaultMeta)).thenReturn(true);

            ChallengeItemMetaCleaner.apply(stack, cleaned, itemFactory);

            verify(stack).setItemMeta(null);
        }
    }

    @Test
    void preservesRealCustomMetadata() {
        ItemStack stack = mock(ItemStack.class);
        ItemMeta cleaned = mock(ItemMeta.class);
        ItemMeta defaultMeta = mock(ItemMeta.class);
        ItemFactory itemFactory = mock(ItemFactory.class);
        when(stack.getType()).thenReturn(Material.SUGAR_CANE);
        when(itemFactory.getItemMeta(Material.SUGAR_CANE)).thenReturn(defaultMeta);
        when(itemFactory.equals(cleaned, defaultMeta)).thenReturn(false);

        ChallengeItemMetaCleaner.apply(stack, cleaned, itemFactory);

        verify(stack).setItemMeta(cleaned);
    }
}
