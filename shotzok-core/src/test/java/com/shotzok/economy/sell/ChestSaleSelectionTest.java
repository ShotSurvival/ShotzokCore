package com.shotzok.economy.sell;

import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.keyshop.provenance.KeyShopProvenanceService;
import java.util.*;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ChestSaleSelectionTest {
    @BeforeAll static void bootstrap() { PaperRegistryTestBootstrap.install(); }
    final SellShulkerTransfer shulkers = mock(SellShulkerTransfer.class);
    final KeyShopProvenanceService provenance = mock(KeyShopProvenanceService.class);
    final SellEligibilityPolicy policy = new SellEligibilityPolicy(provenance);
    final SellPriceSnapshot prices = new SellPriceSnapshot(new EnumMap<>(Map.of(
            Material.STONE, MoneyAmount.ofCents(3), Material.SHULKER_BOX, MoneyAmount.ofCents(9700))), "e".repeat(64));

    @Test void emptyBoxIsSoldButFilledBoxAndRenamedContentsStay() {
        ItemStack empty = item(Material.SHULKER_BOX, 1);
        ItemStack filled = item(Material.SHULKER_BOX, 1);
        ItemStack stone = item(Material.STONE, 64);
        ItemStack renamed = item(Material.STONE, 12);
        when(renamed.getItemMeta().hasDisplayName()).thenReturn(true);
        ItemStack remainder = item(Material.SHULKER_BOX, 1);
        box(empty, null, null); box(filled, stone, renamed);
        when(shulkers.withContents(eq(filled), anyList())).thenAnswer(invocation -> {
            List<ItemStack> contents = invocation.getArgument(1);
            assertNull(contents.get(0)); assertSame(renamed, contents.get(1));
            return remainder;
        });
        Set<Integer> protectedShells = new HashSet<>();
        var batch = select(new ItemStack[]{empty, filled}, protectedShells);
        assertEquals(List.of(Material.SHULKER_BOX, Material.STONE), batch.sold().stream().map(SellPreparedItem::material).toList());
        assertNull(batch.after()[0]); assertSame(remainder, batch.after()[1]);
        assertTrue(protectedShells.contains(1));
    }

    @Test void nextBatchDoesNotSellTheBoxJustEmptiedByThisClick() {
        ItemStack box = item(Material.SHULKER_BOX, 1);
        box(box, null, null);
        var batch = select(new ItemStack[]{box}, new HashSet<>(Set.of(0)));
        assertTrue(batch.sold().isEmpty()); assertSame(box, batch.after()[0]);
    }

    @Test void renamedShellAndBothKindsOfRenamedContentsCannotBypassTheGate() {
        ItemStack shell = item(Material.SHULKER_BOX, 1);
        when(shell.getItemMeta().hasDisplayName()).thenReturn(true);
        box(shell, item(Material.STONE, 64), null);
        ItemStack renamed = item(Material.STONE, 1);
        when(renamed.getItemMeta().hasItemName()).thenReturn(true);
        ItemStack customComponent = item(Material.STONE, 1);
        when(customComponent.hasData(io.papermc.paper.datacomponent.DataComponentTypes.CUSTOM_NAME)).thenReturn(true);
        ItemStack contentsBox = item(Material.SHULKER_BOX, 1);
        box(contentsBox, renamed, customComponent);
        var batch = select(new ItemStack[]{shell, contentsBox}, new HashSet<>());
        assertTrue(batch.sold().isEmpty());
        assertArrayEquals(new ItemStack[]{shell, contentsBox}, batch.after());
    }

    @Test void authenticatedNamedGearWorksButExpiredGearAndMalformedContainersStay() {
        ItemStack signed = item(Material.STONE, 1);
        when(signed.getItemMeta().hasDisplayName()).thenReturn(true);
        when(provenance.verifyCurrent(signed)).thenReturn(true);
        ItemStack expired = item(Material.STONE, 1);
        when(provenance.spent(eq(expired), anyLong())).thenReturn(true);
        ItemStack unreadable = item(Material.SHULKER_BOX, 1);
        when(shulkers.isShulker(unreadable)).thenReturn(true);
        when(shulkers.contents(unreadable)).thenThrow(new IllegalArgumentException());
        var batch = select(new ItemStack[]{signed, expired, unreadable}, new HashSet<>());
        assertEquals(1, batch.sold().size());
        assertNull(batch.after()[0]); assertSame(expired, batch.after()[1]); assertSame(unreadable, batch.after()[2]);
    }

    @Test void oversizedChestIsSplitIntoBoundedBatchesWithoutLosingTheRest() {
        ItemStack[] source = new ItemStack[54];
        Arrays.setAll(source, ignored -> item(Material.STONE, 64));
        var first = select(source, new HashSet<>());
        assertEquals(45, first.sold().size());
        assertEquals(9, Arrays.stream(first.after()).filter(Objects::nonNull).count());
        var second = select(first.after(), new HashSet<>());
        assertEquals(9, second.sold().size());
        assertTrue(Arrays.stream(second.after()).allMatch(Objects::isNull));
    }

    @Test void failedShellRewriteCannotPayForContentsThatWereNotRemoved() {
        ItemStack shell = item(Material.SHULKER_BOX, 1);
        box(shell, item(Material.STONE, 1), null);
        when(shulkers.withContents(eq(shell), anyList())).thenThrow(new IllegalStateException());
        var batch = select(new ItemStack[]{shell}, new HashSet<>());
        assertTrue(batch.sold().isEmpty()); assertSame(shell, batch.after()[0]);
    }

    @Test void axeNeedsTheCurrentProductSignatureAndRemainingLifetime() {
        ItemStack axe = item(Material.GOLDEN_AXE, 1);
        assertFalse(SellAxeListener.usable(axe, provenance));
        when(provenance.verify(axe, "sell_axe")).thenReturn(true);
        assertFalse(SellAxeListener.usable(axe, provenance));
        when(provenance.verifyCurrent(axe)).thenReturn(true);
        assertTrue(SellAxeListener.usable(axe, provenance));
        when(provenance.spent(eq(axe), anyLong())).thenReturn(true);
        assertFalse(SellAxeListener.usable(axe, provenance));
    }

    private ChestSaleSelection.Batch select(ItemStack[] items, Set<Integer> shells) {
        return ChestSaleSelection.select(items, prices, policy, shulkers, provenance, shells);
    }
    private void box(ItemStack shell, ItemStack first, ItemStack second) {
        when(shulkers.isShulker(shell)).thenReturn(true);
        List<ItemStack> contents = new ArrayList<>(Collections.nCopies(27, null));
        contents.set(0, first); contents.set(1, second);
        when(shulkers.contents(shell)).thenReturn(Optional.of(contents));
    }
    static ItemStack item(Material material, int amount) {
        ItemStack item = mock(ItemStack.class);
        when(item.getType()).thenReturn(material); when(item.getAmount()).thenReturn(amount);
        when(item.getItemMeta()).thenReturn(mock(ItemMeta.class)); when(item.clone()).thenReturn(item);
        when(item.serializeAsBytes()).thenReturn(new byte[]{1, (byte)amount});
        return item;
    }
}
