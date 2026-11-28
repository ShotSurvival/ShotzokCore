package com.shotzok.economy.bank;

import com.shotzok.core.PlayerInventoryBarrier;
import com.shotzok.core.ShotzokCorePlugin;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.Server;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.inventory.*;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import static com.shotzok.economy.bank.CashStacksTest.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Exercise the guard before stack handling, in the same order as Bank's listener registration. */
class CashInventoryGesturesTest {
    @BeforeAll static void registry() { com.shotzok.economy.sell.PaperRegistryTestBootstrap.install(); }

    @ParameterizedTest @EnumSource(value = ClickType.class, names = {"SHIFT_LEFT", "SHIFT_RIGHT"})
    void shiftBetweenMainInventoryAndHotbarPreservesEveryBill(ClickType click) throws Exception {
        var h = new Harness(InventoryType.CRAFTING);
        var tokens = bills(53); var existing = bills(60);
        h.storage[9] = physical(tokens); h.storage[0] = physical(existing);
        h.click(h.inventory, 9, click, InventoryAction.MOVE_TO_OTHER_INVENTORY);
        assertNull(h.storage[9]);
        assertEquals(64, h.storage[0].getAmount()); assertEquals(49, h.storage[1].getAmount());
        h.click(h.inventory, 1, click, InventoryAction.MOVE_TO_OTHER_INVENTORY);
        assertNull(h.storage[1]); assertEquals(49, h.storage[9].getAmount());
        assertClaims(h, concat(existing, tokens));
        verify(h.bank, never()).message(any(), anyString());
    }

    @Test void fullHotbarLeavesCashInItsOriginalSlot() throws Exception {
        var h = new Harness(InventoryType.CRAFTING);
        for (int i = 0; i < 9; i++) h.storage[i] = physical(bills(64));
        var original = physical(bills(22)); h.storage[9] = original;
        h.click(h.inventory, 9, ClickType.SHIFT_LEFT, InventoryAction.MOVE_TO_OTHER_INVENTORY);
        assertEquals(CashItems.claims(original), CashItems.claims(h.storage[9]));
    }

    @ParameterizedTest @EnumSource(value = InventoryType.class, names = {"CHEST", "SHULKER_BOX", "ENDER_CHEST"})
    void shiftIntoAndOutOfStorageKeepsIdentities(InventoryType type) throws Exception {
        var h = new Harness(type); var tokens = bills(44); h.storage[9] = physical(tokens);
        h.click(h.inventory, 9, ClickType.SHIFT_LEFT, InventoryAction.MOVE_TO_OTHER_INVENTORY);
        assertNull(h.storage[9]); assertEquals(tokens, CashItems.claims(h.topSlots[0]).orElseThrow());
        h.click(h.top, 0, ClickType.SHIFT_RIGHT, InventoryAction.MOVE_TO_OTHER_INVENTORY);
        assertNull(h.topSlots[0]); assertClaims(h, tokens);
    }

    @Test void enderChestShiftOnlyTransfersWhatFitsUnderTheLimit() throws Exception {
        var h = new Harness(InventoryType.ENDER_CHEST);
        for (int i = 0; i < 15; i++) h.topSlots[i] = physical(bills(64));
        h.topSlots[15] = physical(bills(39)); var tokens = bills(22); h.storage[9] = physical(tokens);
        h.click(h.inventory, 9, ClickType.SHIFT_LEFT, InventoryAction.MOVE_TO_OTHER_INVENTORY);
        assertEquals(40, h.topSlots[15].getAmount());
        assertEquals(tokens.subList(1, 22), CashItems.claims(h.storage[9]).orElseThrow());
        assertEquals(100_000_000, Arrays.stream(h.topSlots).mapToLong(CashItems::value).sum());
    }

    @Test void craftingInputsAndWorkbenchShiftRemainBlocked() throws Exception {
        var h = new Harness(InventoryType.CRAFTING); var tokens = bills(5); h.cursor.set(physical(tokens));
        h.click(h.top, 1, ClickType.LEFT, InventoryAction.PLACE_ALL);
        assertNull(h.topSlots[1]); assertEquals(tokens, CashItems.claims(h.cursor.get()).orElseThrow());
        verify(h.bank).message(h.player, "restricted");
        var workbench = new Harness(InventoryType.WORKBENCH); workbench.storage[9] = physical(tokens);
        workbench.click(workbench.inventory, 9, ClickType.SHIFT_LEFT, InventoryAction.MOVE_TO_OTHER_INVENTORY);
        assertEquals(tokens, CashItems.claims(workbench.storage[9]).orElseThrow());
        verify(workbench.bank).message(workbench.player, "restricted");
    }

    @ParameterizedTest @EnumSource(value = ClickType.class, names = {"DROP", "CONTROL_DROP"})
    void inventoryDropUsesPlayerThrowAndPartitionsBills(ClickType click) throws Exception {
        var h = new Harness(InventoryType.CRAFTING); var tokens = bills(22); h.storage[9] = physical(tokens);
        h.click(h.inventory, 9, click, click == ClickType.DROP ? InventoryAction.DROP_ONE_SLOT : InventoryAction.DROP_ALL_SLOT);
        int count = click == ClickType.DROP ? 1 : 22;
        assertEquals(tokens.subList(0, count), CashItems.claims(h.drops.getFirst().getItemStack()).orElseThrow());
        assertEquals(tokens.subList(count, 22), CashItems.claims(h.storage[9]).orElse(List.of()));
        assertClaims(h, tokens);
        verify(h.player).dropItem(any(ItemStack.class));
        verify(h.manager).callEvent(any(PlayerDropItemEvent.class));
    }

    @ParameterizedTest @EnumSource(value = ClickType.class, names = {"LEFT", "RIGHT", "SHIFT_LEFT", "SHIFT_RIGHT"})
    void outsideCursorDropsPartitionAndUseTheSameDropGuards(ClickType click) throws Exception {
        var h = new Harness(InventoryType.CRAFTING); var tokens = bills(22); h.cursor.set(physical(tokens));
        h.click(null, -999, click, click.isRightClick() ? InventoryAction.DROP_ONE_CURSOR : InventoryAction.DROP_ALL_CURSOR);
        int count = click.isRightClick() ? 1 : 22;
        assertEquals(tokens.subList(0, count), CashItems.claims(h.drops.getFirst().getItemStack()).orElseThrow());
        assertEquals(tokens.subList(count, 22), CashItems.claims(h.cursor.get()).orElse(List.of()));
        assertClaims(h, tokens);
    }

    @Test void cancelledAndRateLimitedDropsRestoreTheSourceWithoutCopyingBills() throws Exception {
        var h = new Harness(InventoryType.CRAFTING); var tokens = bills(22); h.storage[9] = physical(tokens);
        h.cancelDrop = true;
        h.click(h.inventory, 9, ClickType.CONTROL_DROP, InventoryAction.DROP_ALL_SLOT);
        assertEquals(tokens, CashItems.claims(h.storage[9]).orElseThrow());
        verify(h.drops.getFirst()).remove(); assertClaims(h, tokens);
        h.cancelDrop = false;
        // Make the cooldown deterministic; the first accepted attempt starts it once.
        h.bank.config().yaml().set("cash.drop-delay-millis", 60_000);
        h.click(h.inventory, 9, ClickType.DROP, InventoryAction.DROP_ONE_SLOT);
        assertEquals(21, h.storage[9].getAmount());
        h.click(h.inventory, 9, ClickType.CONTROL_DROP, InventoryAction.DROP_ALL_SLOT);
        assertEquals(21, h.storage[9].getAmount());
        verify(h.drops.getLast()).remove(); assertClaims(h, tokens);
    }

    @Test void failedSpawnRestoresTheSourceAndBlockedPlayerCannotMoveOrDropCash() throws Exception {
        var h = new Harness(InventoryType.CRAFTING); var tokens = bills(5); h.storage[9] = physical(tokens);
        when(h.player.dropItem(any(ItemStack.class))).thenReturn(null);
        h.click(h.inventory, 9, ClickType.CONTROL_DROP, InventoryAction.DROP_ALL_SLOT);
        assertEquals(tokens, CashItems.claims(h.storage[9]).orElseThrow());
        clearInvocations(h.player);
        when(h.bank.blocked(h.player.getUniqueId())).thenReturn(true);
        h.click(h.inventory, 9, ClickType.SHIFT_LEFT, InventoryAction.MOVE_TO_OTHER_INVENTORY);
        h.click(h.inventory, 9, ClickType.CONTROL_DROP, InventoryAction.DROP_ALL_SLOT);
        assertEquals(tokens, CashItems.claims(h.storage[9]).orElseThrow());
        verify(h.player, never()).dropItem(any(ItemStack.class));
    }

    @Test void ordinaryHandDropPartitionsTheVanillaSplitAndAcceptsWholeStackDrop() throws Exception {
        var h = new Harness(InventoryType.CRAFTING); var tokens = bills(22);
        h.bank.config().yaml().set("cash.drop-delay-millis", 0);
        h.storage[0] = physical(tokens); when(h.storage[0].getAmount()).thenReturn(21);
        var dropped = physical(tokens); when(dropped.getAmount()).thenReturn(1);
        var entity = h.entity(dropped); var event = new PlayerDropItemEvent(h.player, entity);
        h.dispatchDrop(event); assertFalse(event.isCancelled());
        assertEquals(tokens.subList(0, 1), CashItems.claims(entity.getItemStack()).orElseThrow());
        assertEquals(tokens.subList(1, 22), CashItems.claims(h.storage[0]).orElseThrow());
        var rest = h.entity(h.storage[0]); h.storage[0] = null;
        var full = new PlayerDropItemEvent(h.player, rest); h.dispatchDrop(full);
        assertFalse(full.isCancelled()); assertClaims(h, tokens);
    }

    private static List<CashToken> concat(List<CashToken> a, List<CashToken> b) {
        var result = new ArrayList<>(a); result.addAll(b); return result;
    }
    private static void assertClaims(Harness h, List<CashToken> expected) {
        var actual = new ArrayList<CashToken>();
        for (var item : h.storage) actual.addAll(CashItems.claims(item).orElse(List.of()));
        for (var item : h.topSlots) actual.addAll(CashItems.claims(item).orElse(List.of()));
        actual.addAll(CashItems.claims(h.cursor.get()).orElse(List.of()));
        for (var drop : h.drops) if (drop.isValid()) actual.addAll(CashItems.claims(drop.getItemStack()).orElseThrow());
        assertEquals(expected.size(), actual.size()); assertEquals(new HashSet<>(expected), new HashSet<>(actual));
    }

    private static final class Harness {
        final ShotzokBankModule bank = mock(ShotzokBankModule.class);
        final Player player = mock(Player.class);
        final PlayerInventory inventory = mock(PlayerInventory.class);
        final Inventory top = mock(Inventory.class);
        final InventoryView view = mock(InventoryView.class);
        final PluginManager manager = mock(PluginManager.class);
        final ItemStack[] storage = new ItemStack[41];
        final ItemStack[] topSlots;
        final AtomicReference<ItemStack> cursor = new AtomicReference<>();
        final List<Item> drops = new ArrayList<>();
        final CashGuards guards;
        final CashStacks stacks;
        final PlayerInventoryBarrier barrier;
        boolean cancelDrop;

        Harness(InventoryType type) throws Exception {
            when(bank.config()).thenReturn(BankConfig.read(BankConfigTest.defaults()));
            when(bank.stack(anyList())).thenAnswer(call -> physical(call.getArgument(0)));
            var plugin = mock(ShotzokCorePlugin.class); var server = mock(Server.class);
            when(plugin.getServer()).thenReturn(server); when(server.getPluginManager()).thenReturn(manager);
            when(player.getUniqueId()).thenReturn(UUID.randomUUID()); when(player.getInventory()).thenReturn(inventory);
            when(player.getItemOnCursor()).thenAnswer(call -> cursor.get());
            doAnswer(call -> { cursor.set(call.getArgument(0)); return null; }).when(player).setItemOnCursor(any());
            when(inventory.getType()).thenReturn(InventoryType.PLAYER); wire(inventory, storage);
            when(inventory.getItemInMainHand()).thenAnswer(call -> storage[0]);
            doAnswer(call -> { storage[0] = call.getArgument(0); return null; }).when(inventory).setItemInMainHand(any());
            topSlots = new ItemStack[type == InventoryType.CRAFTING ? 5 : 27];
            when(top.getType()).thenReturn(type); wire(top, topSlots);
            when(top.getHolder(false)).thenReturn(mock(org.bukkit.block.Chest.class));
            when(view.getTopInventory()).thenReturn(top); when(view.getBottomInventory()).thenReturn(inventory);
            guards = new CashGuards(bank, plugin); stacks = new CashStacks(bank, plugin);
            barrier = new PlayerInventoryBarrier(bank::blocked);
            when(player.dropItem(any(ItemStack.class))).thenAnswer(call -> entity(call.getArgument(0)));
            doAnswer(call -> { dispatchDrop(call.getArgument(0)); return null; }).when(manager).callEvent(any(PlayerDropItemEvent.class));
        }
        void dispatchDrop(PlayerDropItemEvent event) {
            if (cancelDrop) event.setCancelled(true); // An earlier protection listener.
            barrier.drop(event);
            if (!event.isCancelled()) guards.drop(event);
            if (!event.isCancelled()) stacks.drop(event);
        }
        Item entity(ItemStack stack) {
            Item item = mock(Item.class); var content = new AtomicReference<>(stack); var valid = new AtomicBoolean(true);
            when(item.getItemStack()).thenAnswer(call -> content.get());
            doAnswer(call -> { content.set(call.getArgument(0)); return null; }).when(item).setItemStack(any());
            when(item.isValid()).thenAnswer(call -> valid.get());
            doAnswer(call -> { valid.set(false); return null; }).when(item).remove();
            drops.add(item); return item;
        }
        void click(Inventory clicked, int slot, ClickType type, InventoryAction action) {
            var event = mock(InventoryClickEvent.class); var cancelled = new AtomicBoolean();
            when(event.getWhoClicked()).thenReturn(player); when(event.getView()).thenReturn(view);
            when(event.getCursor()).thenAnswer(call -> cursor.get());
            when(event.getCurrentItem()).thenAnswer(call -> clicked == null ? null : clicked.getItem(slot));
            when(event.getClickedInventory()).thenReturn(clicked); when(event.getSlot()).thenReturn(slot);
            when(event.getRawSlot()).thenReturn(clicked == inventory ? topSlots.length + slot : slot);
            when(event.getClick()).thenReturn(type); when(event.getAction()).thenReturn(action);
            when(event.isShiftClick()).thenReturn(type.isShiftClick());
            when(event.isLeftClick()).thenReturn(type.isLeftClick()); when(event.isRightClick()).thenReturn(type.isRightClick());
            when(event.isCancelled()).thenAnswer(call -> cancelled.get());
            doAnswer(call -> { cancelled.set(call.getArgument(0)); return null; }).when(event).setCancelled(anyBoolean());
            doAnswer(call -> { clicked.setItem(slot, call.getArgument(0)); return null; }).when(event).setCurrentItem(any());
            barrier.click(event);
            if (!event.isCancelled()) guards.click(event);
            if (!event.isCancelled()) stacks.click(event);
            assertTrue(event.isCancelled(), "Cash gesture should be handled or blocked explicitly");
        }
        private static void wire(Inventory inventory, ItemStack[] slots) {
            when(inventory.getSize()).thenReturn(slots.length); when(inventory.getContents()).thenReturn(slots);
            when(inventory.getItem(anyInt())).thenAnswer(call -> slots[call.getArgument(0)]);
            doAnswer(call -> { slots[call.getArgument(0)] = call.getArgument(1); return null; }).when(inventory).setItem(anyInt(), any());
        }
    }
}
