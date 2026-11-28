package com.shotzok.keyshop;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.shotzok.keyshop.provenance.KeyShopProvenanceService;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.event.inventory.PrepareAnvilEvent;
import org.bukkit.event.inventory.PrepareGrindstoneEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.inventory.PrepareSmithingEvent;
import org.bukkit.inventory.AnvilInventory;
import org.bukkit.inventory.CraftingInventory;
import org.bukkit.inventory.GrindstoneInventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.SmithingInventory;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

class KeyShopTamperGuardTest {
    private final KeyShopTamperGuard guard = new KeyShopTamperGuard();

    /**
     * Every tag the provenance service writes must be enough on its own: an
     * anvil keeps all of them, but a forged or partial set must not slip
     * through either.
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "keyshop_provenance_version",
            "keyshop_provenance_product",
            "keyshop_provenance_template",
            "keyshop_provenance_signature",
            "keyshop_provenance_expires_at",
            "keyshop_provenance_block_budget",
            "keyshop_provenance_blocks_used"})
    void anyProvenanceTagMarksTheStack(String tag) {
        assertTrue(KeyShopProvenanceService.carriesProvenanceTags(tagged(tag)));
    }

    @Test
    void ordinaryItemsAreNotKeyshopGear() {
        assertFalse(KeyShopProvenanceService.carriesProvenanceTags(plain()));
        assertFalse(KeyShopProvenanceService.carriesProvenanceTags(null));
        assertFalse(KeyShopProvenanceService.carriesProvenanceTags(
                tagged("some_other_plugin_tag")));
    }

    @Test
    void anvilRenameClearOrRepairOfKeyshopGearHasNoResult() {
        PrepareAnvilEvent event = mock(PrepareAnvilEvent.class);
        AnvilInventory inventory = mock(AnvilInventory.class);
        when(event.getInventory()).thenReturn(inventory);
        ItemStack item1 = tagged("keyshop_provenance_expires_at");
        when(inventory.getFirstItem()).thenReturn(item1);
        when(inventory.getSecondItem()).thenReturn(null);

        guard.anvil(event);

        verify(event).setResult(null);
    }

    @Test
    void keyshopGearUsedAsTheSacrificeIsRefusedToo() {
        PrepareAnvilEvent event = mock(PrepareAnvilEvent.class);
        AnvilInventory inventory = mock(AnvilInventory.class);
        when(event.getInventory()).thenReturn(inventory);
        ItemStack item2 = plain();
        when(inventory.getFirstItem()).thenReturn(item2);
        ItemStack item3 = tagged("keyshop_provenance_signature");
        when(inventory.getSecondItem()).thenReturn(item3);

        guard.anvil(event);

        verify(event).setResult(null);
    }

    @Test
    void ordinaryAnvilWorkIsUntouched() {
        PrepareAnvilEvent event = mock(PrepareAnvilEvent.class);
        AnvilInventory inventory = mock(AnvilInventory.class);
        when(event.getInventory()).thenReturn(inventory);
        ItemStack item4 = plain();
        when(inventory.getFirstItem()).thenReturn(item4);
        ItemStack item5 = plain();
        when(inventory.getSecondItem()).thenReturn(item5);

        guard.anvil(event);

        verify(event, never()).setResult(any());
    }

    @Test
    void grindstoneCannotStripKeyshopGear() {
        PrepareGrindstoneEvent event = mock(PrepareGrindstoneEvent.class);
        GrindstoneInventory inventory = mock(GrindstoneInventory.class);
        when(event.getInventory()).thenReturn(inventory);
        when(inventory.getUpperItem()).thenReturn(null);
        ItemStack item6 = tagged("keyshop_provenance_block_budget");
        when(inventory.getLowerItem()).thenReturn(item6);

        guard.grindstone(event);

        verify(event).setResult(null);
    }

    @Test
    void smithingCannotUpgradeOrTrimKeyshopGear() {
        PrepareSmithingEvent event = mock(PrepareSmithingEvent.class);
        SmithingInventory inventory = mock(SmithingInventory.class);
        when(event.getInventory()).thenReturn(inventory);
        ItemStack item7 = plain();
        when(inventory.getInputTemplate()).thenReturn(item7);
        ItemStack item8 = tagged("keyshop_provenance_version");
        when(inventory.getInputEquipment()).thenReturn(item8);
        ItemStack item9 = plain();
        when(inventory.getInputMineral()).thenReturn(item9);

        guard.smithing(event);

        verify(event).setResult(null);
    }

    @Test
    void combiningTwoDamagedKeyshopToolsIsRefused() {
        PrepareItemCraftEvent event = mock(PrepareItemCraftEvent.class);
        CraftingInventory inventory = mock(CraftingInventory.class);
        when(event.getInventory()).thenReturn(inventory);
        when(event.isRepair()).thenReturn(true);
        ItemStack item10 = plain();
        when(inventory.getResult()).thenReturn(item10);
        ItemStack[] matrix = new ItemStack[] {
                tagged("keyshop_provenance_blocks_used"), plain(), null};
        when(inventory.getMatrix()).thenReturn(matrix);

        guard.craft(event);

        verify(inventory).setResult(null);
    }

    @Test
    void legacySignedCommoditiesStayOrdinaryCraftingIngredients() {
        PrepareItemCraftEvent event = mock(PrepareItemCraftEvent.class);
        CraftingInventory inventory = mock(CraftingInventory.class);
        when(event.getInventory()).thenReturn(inventory);
        when(event.isRepair()).thenReturn(false);
        ItemStack item11 = plain();
        when(inventory.getResult()).thenReturn(item11);
        ItemStack[] matrix = new ItemStack[] {
                tagged("keyshop_provenance_signature"), plain()};
        when(inventory.getMatrix()).thenReturn(matrix);

        guard.craft(event);

        verify(inventory, never()).setResult(any());
    }

    private static ItemStack plain() {
        return tagged(null);
    }

    private static ItemStack tagged(String tag) {
        ItemStack stack = mock(ItemStack.class);
        when(stack.getType()).thenReturn(Material.NETHERITE_AXE);
        PersistentDataContainer data = mock(PersistentDataContainer.class);
        when(data.has(any(NamespacedKey.class))).thenAnswer(call -> {
            NamespacedKey key = call.getArgument(0);
            return tag != null
                    && key.getNamespace().equals("shotzokcore")
                    && key.getKey().equals(tag);
        });
        when(stack.getPersistentDataContainer()).thenReturn(data);
        return stack;
    }
}
