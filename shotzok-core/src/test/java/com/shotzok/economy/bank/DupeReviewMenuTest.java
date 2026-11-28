package com.shotzok.economy.bank;

import com.shotzok.core.ShotzokCorePlugin;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.*;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.*;
import org.mockito.MockedStatic;
import org.mockito.MockedConstruction;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DupeReviewMenuTest {
    @BeforeAll static void registry() { com.shotzok.economy.sell.PaperRegistryTestBootstrap.install(); }
    @Test void openingACaseShowsDetailsWithoutAssignmentOrChatDump() throws Exception {
        try (var h = new Harness()) {
            h.menu.open(h.player); assertEquals(54, h.current.get().getSize());
            assertTrue(h.name(0).contains("#7")); h.click(0);
            assertEquals(27, h.current.get().getSize()); assertEquals("Assign to me", h.name(10));
            assertTrue(h.lore(4).contains("NoaxhEXE")); assertFalse(h.lore(4).contains(h.actor.toString()));
            verify(h.store, never()).reviewCash(anyLong(), anyString(), anyString(), anyString());
            verify(h.bank, never()).message(any(), anyString(), anyMap());
            h.click(22); assertEquals(54, h.current.get().getSize());
        }
    }
    @Test void assignmentIsExplicitAndHistoryShowsNamesInsideItsOwnMenu() throws Exception {
        try (var h = new Harness()) {
            h.menu.detail(h.player, 7); h.click(10);
            verify(h.store).reviewCash(eq(7L), eq(h.actor.toString()), eq("ASSIGN"), anyString());
            h.click(15); assertEquals(54, h.current.get().getSize());
            assertTrue(h.lore(0).contains("NoaxhEXE")); assertFalse(h.lore(0).contains(h.actor.toString()));
            verify(h.bank, never()).message(eq(h.player), eq("case-event"), anyMap());
            h.click(49); assertEquals(27, h.current.get().getSize());
        }
    }
    @Test void financialDecisionRequiresConfirmAndRechecksPermissionAndCaseVersion() throws Exception {
        try (var h = new Harness()) {
            h.menu.confirm(h.player, h.entry, "REISSUE", h.actor, "Verified original holder");
            assertTrue(h.lore(4).contains("NoaxhEXE"));
            verify(h.store, never()).resolveCash(anyLong(), anyLong(), any(), any(), anyString(), anyString(), anyString());
            when(h.player.hasPermission("shotzokcore.dupe.resolve")).thenReturn(false); h.click(11);
            verify(h.store, never()).resolveCash(anyLong(), anyLong(), any(), any(), anyString(), anyString(), anyString());
            when(h.player.hasPermission("shotzokcore.dupe.resolve")).thenReturn(true); h.click(11);
            verify(h.store).resolveCash(eq(7L), eq(12345L), any(UUID.class), eq(h.actor), eq(h.actor.toString()), eq("REISSUE"), eq("Verified original holder"));
        }
    }
    private static final class Harness implements AutoCloseable {
        final ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class); final ShotzokBankModule bank = mock(ShotzokBankModule.class);
        final BankPersistenceService store = mock(BankPersistenceService.class); final Player player = mock(Player.class);
        final UUID actor = UUID.randomUUID(); final AtomicReference<Inventory> current = new AtomicReference<>();
        final InventoryView view = mock(InventoryView.class); final DupeCase entry = new DupeCase(7, UUID.randomUUID(), 5_300_000,
                "OPEN", "", 12345, true, "Copies at player:" + actor + ":3", "DUPLICATE", "Copies at player:" + actor + ":3");
        final MockedStatic<Bukkit> bukkit; final MockedConstruction<ItemStack> items; final DupeReviewMenu menu;
        Harness() throws Exception {
            var config = BankConfig.read(BankConfigTest.defaults()); when(bank.config()).thenReturn(config); when(bank.format(anyLong())).thenReturn("$53,000");
            when(plugin.isEnabled()).thenReturn(true); when(player.getUniqueId()).thenReturn(actor); when(player.getName()).thenReturn("NoaxhEXE");
            when(player.isOnline()).thenReturn(true); when(player.hasPermission(anyString())).thenReturn(true); when(player.getOpenInventory()).thenReturn(view);
            when(view.getTopInventory()).thenAnswer(call -> current.get());
            when(player.openInventory(any(Inventory.class))).thenAnswer(call -> { current.set(call.getArgument(0)); return view; });
            when(store.cashCases(anyLong(), anyInt(), anyString())).thenReturn(CompletableFuture.completedFuture(List.of(entry)));
            when(store.cashCases(anyLong(), anyInt())).thenReturn(CompletableFuture.completedFuture(List.of(entry)));
            when(store.reviewCash(anyLong(), anyString(), anyString(), anyString())).thenReturn(CompletableFuture.completedFuture(true));
            when(store.cashCaseHistory(anyLong(), anyLong())).thenReturn(CompletableFuture.completedFuture(List.of(new CashCaseEvent(1, actor.toString(), "NOTE", "Reviewed by " + actor, 12345))));
            when(store.resolveCash(anyLong(), anyLong(), any(), any(), anyString(), anyString(), anyString())).thenReturn(CompletableFuture.completedFuture(new CashResult(CashResult.State.COMPLETED, "")));
            var scheduler = mock(BukkitScheduler.class);
            when(scheduler.runTask(eq(plugin), any(Runnable.class))).thenAnswer(call -> { ((Runnable) call.getArgument(1)).run(); return null; });
            bukkit = mockStatic(Bukkit.class); bukkit.when(Bukkit::getScheduler).thenReturn(scheduler); bukkit.when(() -> Bukkit.getPlayer(actor)).thenReturn(player);
            bukkit.when(() -> Bukkit.createInventory(any(InventoryHolder.class), anyInt(), any(Component.class))).thenAnswer(call -> {
                int size = call.getArgument(1); var inventory = mock(Inventory.class); ItemStack[] contents = new ItemStack[size];
                when(inventory.getSize()).thenReturn(size); when(inventory.getHolder(false)).thenReturn(call.getArgument(0));
                when(inventory.getItem(anyInt())).thenAnswer(c -> contents[(int)c.getArgument(0)]);
                doAnswer(c -> { contents[(int)c.getArgument(0)] = c.getArgument(1); return null; }).when(inventory).setItem(anyInt(), any()); return inventory;
            });
            items = mockConstruction(ItemStack.class, (item, context) -> {
                var meta = mock(ItemMeta.class); var name = new AtomicReference<Component>(); var lore = new AtomicReference<List<Component>>(List.of());
                when(item.getItemMeta()).thenReturn(meta); when(meta.getPersistentDataContainer()).thenReturn(mock(PersistentDataContainer.class));
                doAnswer(call -> { name.set(call.getArgument(0)); return null; }).when(meta).displayName(any(Component.class));
                doAnswer(call -> { lore.set(call.getArgument(0)); return null; }).when(meta).lore(anyList());
                when(meta.displayName()).thenAnswer(call -> name.get()); when(meta.lore()).thenAnswer(call -> lore.get());
            });
            menu = new DupeReviewMenu(plugin, bank, store);
        }
        String name(int slot) { return PlainTextComponentSerializer.plainText().serialize(current.get().getItem(slot).getItemMeta().displayName()); }
        String lore(int slot) { return current.get().getItem(slot).getItemMeta().lore().stream().map(PlainTextComponentSerializer.plainText()::serialize).collect(java.util.stream.Collectors.joining("\n")); }
        void click(int slot) {
            var event = mock(InventoryClickEvent.class); when(event.getWhoClicked()).thenReturn(player); when(event.getView()).thenReturn(view);
            when(event.getRawSlot()).thenReturn(slot); when(event.isLeftClick()).thenReturn(true); menu.click(event); verify(event).setCancelled(true);
        }
        public void close() { items.close(); bukkit.close(); }
    }
}
