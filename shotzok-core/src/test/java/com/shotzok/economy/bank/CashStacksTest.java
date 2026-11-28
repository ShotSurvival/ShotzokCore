package com.shotzok.economy.bank;

import com.shotzok.core.ShotzokCorePlugin;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.*;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.*;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CashStacksTest {
    @BeforeAll static void registry() { com.shotzok.economy.sell.PaperRegistryTestBootstrap.install(); }
    static List<CashToken> bills(int count) { return java.util.stream.IntStream.range(0, count).mapToObj(i -> CashToken.issue(100_000, 1)).toList(); }
    static ItemStack physical(List<CashToken> tokens) {
        if (tokens.isEmpty()) return null;
        ItemStack item = mock(ItemStack.class); ItemMeta meta = mock(ItemMeta.class); PersistentDataContainer data = mock(PersistentDataContainer.class);
        when(item.getType()).thenReturn(Material.PAPER); when(item.getAmount()).thenReturn(tokens.size()); when(item.hasItemMeta()).thenReturn(true);
        when(item.getItemMeta()).thenReturn(meta); when(meta.getPersistentDataContainer()).thenReturn(data); when(item.getPersistentDataContainer()).thenReturn(data);
        var key = NamespacedKey.fromString("shotzokcore:cash_stack");
        when(data.has(key)).thenReturn(true); when(data.get(key, PersistentDataType.BYTE_ARRAY)).thenReturn(CashItems.encodeStack(tokens));
        return item;
    }
    @Test void everyBillSurvivesEncodingAndMalformedCountsOrRepeatedIdsAreRejected() throws Exception {
        var tokens = bills(53); assertEquals(tokens, CashItems.decodeStack(CashItems.encodeStack(tokens)));
        var item = physical(tokens); assertEquals(5_300_000, CashItems.value(item));
        when(item.getAmount()).thenReturn(54); assertEquals(Long.MAX_VALUE, CashItems.value(item));
        assertFalse(CashItems.validAmount(item, tokens));
        assertThrows(IllegalArgumentException.class, () -> CashItems.encodeStack(List.of(tokens.getFirst(), tokens.getFirst())));
        byte[] malformed = CashItems.encodeStack(tokens); malformed[7] = 64;
        assertThrows(java.io.IOException.class, () -> CashItems.decodeStack(malformed));
    }
    @Test void rightClickPickupAndSingleBillPlacementPartitionTheOriginalIdentities() throws Exception {
        var h = new Harness(InventoryType.CHEST); var original = bills(53); h.slots[0] = physical(original);
        h.click(0, ClickType.RIGHT);
        assertEquals(original.subList(0, 27), CashItems.claims(h.cursor.get()).orElseThrow());
        assertEquals(original.subList(27, 53), CashItems.claims(h.slots[0]).orElseThrow());
        h.click(1, ClickType.RIGHT);
        assertEquals(List.of(original.getFirst()), CashItems.claims(h.slots[1]).orElseThrow());
        assertEquals(26, h.cursor.get().getAmount());
        h.click(0, ClickType.LEFT);
        assertNull(h.cursor.get()); assertEquals(52, h.slots[0].getAmount());
        Set<CashToken> all = new HashSet<>(CashItems.claims(h.slots[0]).orElseThrow()); all.addAll(CashItems.claims(h.slots[1]).orElseThrow());
        assertEquals(new HashSet<>(original), all);
    }
    @Test void mergingCapsAt64AndNeverCreatesOrLosesAnIdentity() throws Exception {
        var h = new Harness(InventoryType.CHEST); var one = bills(53); var two = bills(20);
        h.slots[0] = physical(one); h.cursor.set(physical(two)); h.click(0, ClickType.LEFT);
        assertEquals(64, h.slots[0].getAmount()); assertEquals(9, h.cursor.get().getAmount());
        Set<CashToken> all = new HashSet<>(CashItems.claims(h.slots[0]).orElseThrow()); all.addAll(CashItems.claims(h.cursor.get()).orElseThrow());
        assertEquals(73, all.size()); assertTrue(all.containsAll(one)); assertTrue(all.containsAll(two));
    }
    @Test void combiningCopiedStacksDoesNotSilentlySpendOrMergeTheirSharedIdentities() throws Exception {
        var h = new Harness(InventoryType.CHEST); var tokens = bills(10); h.slots[0] = physical(tokens); h.cursor.set(physical(tokens));
        h.click(0, ClickType.LEFT);
        assertEquals(10, h.slots[0].getAmount()); assertEquals(10, h.cursor.get().getAmount());
        verify(h.bank).flag(eq(tokens.getFirst()), eq("DUPLICATE"), anyString());
    }
    @Test void singleBillPlacementAtEnderChestLimitAcceptsOnlyTheRemainingSpace() throws Exception {
        var h = new Harness(InventoryType.ENDER_CHEST);
        for (int i = 0; i < 15; i++) h.slots[i] = physical(bills(64)); h.slots[15] = physical(bills(39));
        h.cursor.set(physical(bills(53))); h.click(16, ClickType.RIGHT);
        assertEquals(1, h.slots[16].getAmount()); assertEquals(52, h.cursor.get().getAmount());
        h.click(17, ClickType.RIGHT); assertNull(h.slots[17]); assertEquals(52, h.cursor.get().getAmount());
    }
    @Test void multiSlotCashDragIsRefusedWithoutWritingSlotsOrCursor() throws Exception {
        // Paper restores the original cursor after a cancelled drag, so any split written
        // here would leave every identity on the cursor as well as in the slots.
        var h = new Harness(InventoryType.CHEST); var tokens = bills(9); var original = physical(tokens); h.cursor.set(original);
        var drag = mock(InventoryDragEvent.class); when(drag.getWhoClicked()).thenReturn(h.player); when(drag.getView()).thenReturn(h.view);
        when(drag.getOldCursor()).thenReturn(original);
        var amount = mock(ItemStack.class); when(amount.getAmount()).thenReturn(4);
        when(drag.getNewItems()).thenReturn(new LinkedHashMap<>(Map.of(0, amount, 1, amount)));
        h.stacks.drag(drag); verify(drag).setCancelled(true);
        assertNull(h.slots[0]); assertNull(h.slots[1]); assertSame(original, h.cursor.get());
        verify(h.player, never()).setItemOnCursor(any()); verify(h.view, never()).setItem(anyInt(), any());
        verify(h.top, never()).setItem(anyInt(), any());
    }
    @Test void rightDragSpreadsOneBillPerSlotAfterTheCancelRestoredTheCursor() throws Exception {
        var h = new Harness(InventoryType.CHEST); var original = bills(9); h.cursor.set(physical(original));
        h.stacks.spread(h.player, h.view, original, List.of(0, 1, 2), true);
        for (int slot = 0; slot < 3; slot++) assertEquals(1, h.slots[slot].getAmount());
        assertEquals(6, h.cursor.get().getAmount());
        Set<CashToken> all = new HashSet<>(CashItems.claims(h.cursor.get()).orElseThrow());
        for (int slot = 0; slot < 3; slot++) all.addAll(CashItems.claims(h.slots[slot]).orElseThrow());
        assertEquals(new HashSet<>(original), all, "every bill is in exactly one place");
        assertEquals(9, all.size());
    }
    @Test void leftDragSplitsEvenlyAndKeepsTheRemainderOnTheCursor() throws Exception {
        var h = new Harness(InventoryType.CHEST); var original = bills(10); h.cursor.set(physical(original));
        h.stacks.spread(h.player, h.view, original, List.of(3, 4, 5), false);
        for (int slot = 3; slot < 6; slot++) assertEquals(3, h.slots[slot].getAmount());
        assertEquals(1, h.cursor.get().getAmount());
    }
    @Test void spreadDoesNothingWhenTheCursorChangedBeforeTheNextTick() throws Exception {
        var h = new Harness(InventoryType.CHEST); var original = bills(9); h.cursor.set(physical(bills(9)));
        h.stacks.spread(h.player, h.view, original, List.of(0, 1), true);
        assertNull(h.slots[0]); assertNull(h.slots[1]); assertEquals(9, h.cursor.get().getAmount());
        verify(h.view, never()).setItem(anyInt(), any());
    }
    @Test void doubleClickCollectsEveryCompatibleBillOntoTheCursorWithoutReadingPastTheMenu() throws Exception {
        var h = new Harness(InventoryType.CHEST); var a = bills(5); var b = bills(7); var held = bills(3);
        h.slots[2] = physical(a); h.slots[20] = physical(b); h.cursor.set(physical(held));
        h.click(20, ClickType.DOUBLE_CLICK);
        assertNull(h.slots[2]); assertNull(h.slots[20]);
        Set<CashToken> all = new HashSet<>(CashItems.claims(h.cursor.get()).orElseThrow());
        assertEquals(15, all.size()); assertTrue(all.containsAll(a)); assertTrue(all.containsAll(b)); assertTrue(all.containsAll(held));
    }
    @Test void collectableSlotsStayInsideTheRealMenu() {
        var view = mock(InventoryView.class); var top = mock(Inventory.class); when(view.getTopInventory()).thenReturn(top);
        when(top.getType()).thenReturn(InventoryType.CRAFTING); when(top.getSize()).thenReturn(5);
        assertEquals(45, CashStacks.collectableSlots(view));
        when(top.getType()).thenReturn(InventoryType.CHEST); when(top.getSize()).thenReturn(54);
        assertEquals(90, CashStacks.collectableSlots(view));
    }
    @Test void spreadShareMatchesVanillaDragAmounts() {
        assertEquals(1, CashStacks.spreadShare(9, 3, true));
        assertEquals(3, CashStacks.spreadShare(10, 3, false));
        assertEquals(0, CashStacks.spreadShare(2, 3, false));
        assertEquals(0, CashStacks.spreadShare(5, 0, true));
    }
    @Test void containerQuickMoveFillsTheHotbarFromTheRightLikeVanilla() {
        int[] order = CashStacks.containerToPlayerOrder();
        assertEquals(36, order.length); assertEquals(36, Arrays.stream(order).distinct().count());
        assertEquals(8, order[0]); assertEquals(0, order[8]); assertEquals(35, order[9]); assertEquals(9, order[35]);
    }
    @Test void ordinaryDragsAreLeftToVanilla() throws Exception {
        var h = new Harness(InventoryType.CHEST); var drag = mock(InventoryDragEvent.class);
        var stone = mock(ItemStack.class); when(stone.getType()).thenReturn(Material.STONE);
        when(drag.getWhoClicked()).thenReturn(h.player); when(drag.getOldCursor()).thenReturn(stone);
        h.stacks.drag(drag); verify(drag, never()).setCancelled(true);
    }
    private static final class Harness {
        final ShotzokBankModule bank = mock(ShotzokBankModule.class); final Player player = mock(Player.class);
        final Inventory top = mock(Inventory.class); final InventoryView view = mock(InventoryView.class);
        final ItemStack[] slots = new ItemStack[27]; final AtomicReference<ItemStack> cursor = new AtomicReference<>();
        final CashStacks stacks;
        Harness(InventoryType type) throws Exception {
            when(bank.config()).thenReturn(BankConfig.read(BankConfigTest.defaults()));
            when(bank.stack(anyList())).thenAnswer(call -> physical(call.getArgument(0)));
            when(player.getUniqueId()).thenReturn(UUID.randomUUID()); when(player.getInventory()).thenReturn(mock(PlayerInventory.class));
            when(player.isOnline()).thenReturn(true); when(player.getOpenInventory()).thenReturn(view);
            when(player.getItemOnCursor()).thenAnswer(call -> cursor.get());
            when(view.getSlotType(anyInt())).thenReturn(InventoryType.SlotType.CONTAINER);
            doAnswer(call -> { cursor.set(call.getArgument(0)); return null; }).when(player).setItemOnCursor(any());
            when(top.getType()).thenReturn(type); when(top.getSize()).thenReturn(27);
            when(top.getHolder(false)).thenReturn(mock(org.bukkit.block.Chest.class)); when(top.getContents()).thenReturn(slots);
            when(top.getItem(anyInt())).thenAnswer(call -> slots[call.getArgument(0)]);
            doAnswer(call -> { slots[call.getArgument(0)] = call.getArgument(1); return null; }).when(top).setItem(anyInt(), any());
            when(view.getTopInventory()).thenReturn(top); when(view.getInventory(anyInt())).thenReturn(top);
            when(view.getItem(anyInt())).thenAnswer(call -> { int raw = call.getArgument(0); return raw < slots.length ? slots[raw] : null; });
            when(view.getInventory(anyInt())).thenAnswer(call -> (int) call.getArgument(0) < slots.length ? top : null);
            doAnswer(call -> { slots[call.getArgument(0)] = call.getArgument(1); return null; }).when(view).setItem(anyInt(), any());
            stacks = new CashStacks(bank, mock(ShotzokCorePlugin.class));
        }
        void click(int index, ClickType type) {
            var event = mock(InventoryClickEvent.class); when(event.getWhoClicked()).thenReturn(player); when(event.getView()).thenReturn(view);
            when(event.getCursor()).thenAnswer(call -> cursor.get()); when(event.getCurrentItem()).thenAnswer(call -> slots[index]);
            when(event.getRawSlot()).thenReturn(index); when(event.getSlot()).thenReturn(index); when(event.getClickedInventory()).thenReturn(top);
            when(event.getClick()).thenReturn(type); when(event.isRightClick()).thenReturn(type == ClickType.RIGHT);
            when(event.isLeftClick()).thenReturn(type == ClickType.LEFT);
            doAnswer(call -> { slots[index] = call.getArgument(0); return null; }).when(event).setCurrentItem(any());
            stacks.click(event); verify(event).setCancelled(true);
        }
    }
}
