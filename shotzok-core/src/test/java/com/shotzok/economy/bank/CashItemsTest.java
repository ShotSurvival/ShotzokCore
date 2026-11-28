package com.shotzok.economy.bank;

import org.bukkit.*;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.*;
import java.util.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CashItemsTest {
    @BeforeAll static void registry() { com.shotzok.economy.sell.PaperRegistryTestBootstrap.install(); }
    static ItemStack cash(int bills) {
        var token = CashToken.issue(100_000, bills); ItemStack item = mock(ItemStack.class); ItemMeta meta = mock(ItemMeta.class);
        PersistentDataContainer data = mock(PersistentDataContainer.class);
        when(item.getType()).thenReturn(Material.PAPER); when(item.getAmount()).thenReturn(1); when(item.hasItemMeta()).thenReturn(true);
        when(item.getItemMeta()).thenReturn(meta); when(meta.getPersistentDataContainer()).thenReturn(data); when(item.getPersistentDataContainer()).thenReturn(data);
        when(data.has(NamespacedKey.fromString("shotzokcore:cash_serial"))).thenReturn(true);
        when(data.get(NamespacedKey.fromString("shotzokcore:cash_serial"), PersistentDataType.STRING)).thenReturn(token.serial().toString());
        when(data.get(NamespacedKey.fromString("shotzokcore:cash_denomination"), PersistentDataType.LONG)).thenReturn(token.denominationCents());
        when(data.get(NamespacedKey.fromString("shotzokcore:cash_bills"), PersistentDataType.INTEGER)).thenReturn(token.bills());
        when(data.get(NamespacedKey.fromString("shotzokcore:cash_authentication"), PersistentDataType.STRING)).thenReturn(token.authentication());
        return item;
    }
    @Test void billCountIsAuthenticatedAndVanillaAmountsCannotHideExtraValue() {
        var item = cash(64); assertEquals(6_400_000, CashItems.value(item)); assertTrue(CashItems.contains(item));
        when(item.getAmount()).thenReturn(2); assertEquals(12_800_000, CashItems.value(item));
    }
    @Test void nestedBundleCannotHideCashFromStorageOrTradingRules() {
        var nested = cash(12); var item = bundle(nested);
        assertTrue(CashItems.contains(item)); assertEquals(1_200_000, CashItems.value(item));
        when(item.getAmount()).thenReturn(2); assertEquals(2_400_000, CashItems.value(item));
    }
    @Test void shulkerAndOtherContainerItemsAreReadFromTheirComponentsWithoutBuildingMeta() {
        var bills = cash(3);
        var shulker = container(Material.SHULKER_BOX, null, bills);
        assertTrue(CashItems.contains(shulker)); assertEquals(300_000, CashItems.value(shulker));
        // A chest picked with its contents stores items the same way and follows the same rule.
        var chest = container(Material.CHEST, bills);
        assertTrue(CashItems.contains(chest));
        var empty = container(Material.SHULKER_BOX, (ItemStack) null);
        assertFalse(CashItems.contains(empty)); assertEquals(0, CashItems.value(empty));
        verify(shulker, never()).getItemMeta(); verify(chest, never()).getItemMeta(); verify(bills, never()).getItemMeta();
    }
    @Test void storageNestedPastTheScanDepthIsRefusedRatherThanTrusted() {
        var innermost = bundle(); // Empty, but four levels down nothing is read any further.
        var outer = bundle(bundle(bundle(bundle(innermost))));
        assertTrue(CashItems.contains(outer)); assertEquals(Long.MAX_VALUE, CashItems.value(outer));
    }
    static ItemStack bundle(ItemStack... children) {
        var item = mock(ItemStack.class); var contents = mock(io.papermc.paper.datacomponent.item.BundleContents.class);
        when(item.getType()).thenReturn(Material.BUNDLE); when(item.getAmount()).thenReturn(1);
        when(contents.contents()).thenReturn(Arrays.asList(children));
        when(item.getData(io.papermc.paper.datacomponent.DataComponentTypes.BUNDLE_CONTENTS)).thenReturn(contents);
        when(item.hasData(io.papermc.paper.datacomponent.DataComponentTypes.BUNDLE_CONTENTS)).thenReturn(true);
        return item;
    }
    static ItemStack container(Material material, ItemStack... slots) {
        var item = mock(ItemStack.class); var contents = mock(io.papermc.paper.datacomponent.item.ItemContainerContents.class);
        when(item.getType()).thenReturn(material); when(item.getAmount()).thenReturn(1);
        when(contents.contents()).thenReturn(Arrays.asList(slots));
        when(item.getData(io.papermc.paper.datacomponent.DataComponentTypes.CONTAINER)).thenReturn(contents);
        when(item.hasData(io.papermc.paper.datacomponent.DataComponentTypes.CONTAINER)).thenReturn(true);
        return item;
    }
    @Test void malformedClaimIsRecognizedButNeverAcceptedAsOrdinaryPaper() {
        var item = cash(1); when(item.getItemMeta().getPersistentDataContainer().get(NamespacedKey.fromString("shotzokcore:cash_authentication"), PersistentDataType.STRING)).thenReturn("bad");
        assertTrue(CashItems.contains(item)); assertTrue(CashItems.read(item).isEmpty()); assertEquals(Long.MAX_VALUE, CashItems.value(item));
        assertSame(item, CashItems.withGlint(item, true), "malformed cash is never restyled as a valid bill");
    }
    @Test void oldPaperCashGainsGlintWithoutChangingItsClaimsOrCount() {
        var tokens = CashStacksTest.bills(2);
        var old = CashStacksTest.physical(tokens);
        var copy = CashStacksTest.physical(tokens);
        var oldMeta = old.getItemMeta();
        var copyMeta = copy.getItemMeta();
        doThrow(new IllegalStateException("No glint override")).when(oldMeta).getEnchantmentGlintOverride();
        when(copyMeta.hasEnchantmentGlintOverride()).thenReturn(true);
        when(copyMeta.getEnchantmentGlintOverride()).thenReturn(true);
        when(old.clone()).thenReturn(copy);
        assertFalse(old.getItemMeta().hasEnchantmentGlintOverride());
        var updated = CashItems.withGlint(old, true);
        assertSame(copy, updated);
        assertEquals(Boolean.TRUE, updated.getItemMeta().getEnchantmentGlintOverride());
        assertEquals(tokens, CashItems.claims(updated).orElseThrow());
        assertEquals(old.getAmount(), updated.getAmount());
        assertArrayEquals(old.getPersistentDataContainer().get(NamespacedKey.fromString("shotzokcore:cash_stack"), PersistentDataType.BYTE_ARRAY),
                updated.getPersistentDataContainer().get(NamespacedKey.fromString("shotzokcore:cash_stack"), PersistentDataType.BYTE_ARRAY));
        assertSame(updated, CashItems.withGlint(updated, true));
        verify(copyMeta).setEnchantmentGlintOverride(true);
        verify(copy).setItemMeta(copyMeta);
    }
    @Test void configuredFalseKeepsAnAlreadyUnenchantedBillUnchanged() {
        var item = CashStacksTest.physical(CashStacksTest.bills(1));
        when(item.getItemMeta().hasEnchantmentGlintOverride()).thenReturn(true);
        when(item.getItemMeta().getEnchantmentGlintOverride()).thenReturn(false);
        assertSame(item, CashItems.withGlint(item, false));
        verify(item, never()).clone();
    }
    @Test void newlyIssuedPaperHasTheConfiguredVisualGlint() {
        var meta = mock(ItemMeta.class);
        var data = mock(PersistentDataContainer.class);
        when(meta.getPersistentDataContainer()).thenReturn(data);
        try (var items = mockConstruction(ItemStack.class, (item, context) -> when(item.getItemMeta()).thenReturn(meta))) {
            CashItems.stack(CashStacksTest.bills(1), Material.PAPER, "&fBill", List.of(), "$1,000", "$1,000", true);
            verify(meta).setEnchantmentGlintOverride(true);
            verify(data).set(eq(NamespacedKey.fromString("shotzokcore:cash_stack")), eq(PersistentDataType.BYTE_ARRAY), any(byte[].class));
            assertEquals(1, items.constructed().size());
        }
    }
}
