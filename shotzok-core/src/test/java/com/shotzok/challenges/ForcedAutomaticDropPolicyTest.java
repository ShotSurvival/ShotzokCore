package com.shotzok.challenges;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

class ForcedAutomaticDropPolicyTest {
    @Test
    void acceptsPistonBrokenBambooDrop() {
        assertTrue(ForcedAutomaticDropPolicy.hasMatchingDrop(
                List.of(stack(Material.BAMBOO, 1)),
                Material.BAMBOO));
    }

    @Test
    void acceptsMultiItemSeaPickleDrop() {
        assertTrue(ForcedAutomaticDropPolicy.hasMatchingDrop(
                List.of(stack(Material.SEA_PICKLE, 4)),
                Material.SEA_PICKLE));
    }

    @Test
    void rejectsMissingWrongAndAirDrops() {
        assertFalse(ForcedAutomaticDropPolicy.hasMatchingDrop(List.of(), Material.BAMBOO));
        assertFalse(ForcedAutomaticDropPolicy.hasMatchingDrop(
                List.of(stack(Material.STONE, 1)),
                Material.BAMBOO));
        assertFalse(ForcedAutomaticDropPolicy.hasMatchingDrop(
                List.of(stack(Material.BAMBOO, 1)),
                Material.AIR));
    }

    private ItemStack stack(Material material, int amount) {
        ItemStack stack = mock(ItemStack.class);
        when(stack.getType()).thenReturn(material);
        when(stack.getAmount()).thenReturn(amount);
        return stack;
    }
}
