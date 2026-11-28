package com.shotzok.economy.bank;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.BlockInventoryHolder;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class CashPresentationTest {
    @BeforeAll static void registry() { com.shotzok.economy.sell.PaperRegistryTestBootstrap.install(); }

    @Test void oldCashInPlayerEnderCursorAndOpenChestConvertsWithoutLosingClaims() throws Exception {
        var bank = mock(ShotzokBankModule.class);
        when(bank.config()).thenReturn(BankConfig.read(BankConfigTest.defaults()));
        var player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        var own = slots(mock(PlayerInventory.class), 41, InventoryType.PLAYER);
        var ender = slots(mock(Inventory.class), 27, InventoryType.ENDER_CHEST);
        var chest = slots(mock(Inventory.class), 27, InventoryType.CHEST);
        when(chest.inventory.getHolder(false)).thenReturn(mock(BlockInventoryHolder.class));
        var view = mock(InventoryView.class);
        when(view.getTopInventory()).thenReturn(chest.inventory);
        when(player.getInventory()).thenReturn((PlayerInventory) own.inventory);
        when(player.getEnderChest()).thenReturn(ender.inventory);
        when(player.getOpenInventory()).thenReturn(view);
        own.items[0] = oldBill(); ender.items[0] = oldBill(); chest.items[0] = oldBill();
        var cursor = oldBill(); when(player.getItemOnCursor()).thenReturn(cursor);
        var ownClaims = CashItems.claims(own.items[0]).orElseThrow();
        var enderClaims = CashItems.claims(ender.items[0]).orElseThrow();
        var chestClaims = CashItems.claims(chest.items[0]).orElseThrow();
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of(player));
            new CashPresentation(bank).scanOne();
        }
        assertEquals(ownClaims, CashItems.claims(own.items[0]).orElseThrow());
        assertEquals(enderClaims, CashItems.claims(ender.items[0]).orElseThrow());
        assertEquals(chestClaims, CashItems.claims(chest.items[0]).orElseThrow());
        assertGlow(own.items[0]); assertGlow(ender.items[0]); assertGlow(chest.items[0]);
        verify(player).setItemOnCursor(argThat(updated ->
                Boolean.TRUE.equals(updated.getItemMeta().getEnchantmentGlintOverride())
                        && CashItems.claims(updated).equals(CashItems.claims(cursor))));
    }

    @Test void pendingCashTransferPreventsMigration() throws Exception {
        var bank = mock(ShotzokBankModule.class);
        var player = mock(Player.class);
        var id = UUID.randomUUID(); when(player.getUniqueId()).thenReturn(id);
        when(bank.blocked(id)).thenReturn(true);
        var inventory = slots(mock(PlayerInventory.class), 41, InventoryType.PLAYER);
        inventory.items[0] = oldBill(); when(player.getInventory()).thenReturn((PlayerInventory) inventory.inventory);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of(player));
            new CashPresentation(bank).scanOne();
        }
        assertEquals(Boolean.FALSE, inventory.items[0].getItemMeta().getEnchantmentGlintOverride());
        verify(inventory.inventory, never()).setItem(anyInt(), any());
        verify(bank, never()).config();
    }

    private static ItemStack oldBill() {
        var tokens = CashStacksTest.bills(1);
        var old = CashStacksTest.physical(tokens);
        var updated = CashStacksTest.physical(tokens);
        when(old.getItemMeta().getEnchantmentGlintOverride()).thenReturn(false);
        when(updated.getItemMeta().getEnchantmentGlintOverride()).thenReturn(true);
        when(old.clone()).thenReturn(updated);
        return old;
    }
    private static void assertGlow(ItemStack item) {
        assertEquals(Boolean.TRUE, item.getItemMeta().getEnchantmentGlintOverride());
    }
    private static <T extends Inventory> Slots slots(T inventory, int size, InventoryType type) {
        var items = new ItemStack[size];
        when(inventory.getSize()).thenReturn(size);
        when(inventory.getType()).thenReturn(type);
        when(inventory.getItem(anyInt())).thenAnswer(call -> items[(int) call.getArgument(0)]);
        doAnswer(call -> { items[(int) call.getArgument(0)] = call.getArgument(1); return null; })
                .when(inventory).setItem(anyInt(), any());
        return new Slots(inventory, items);
    }
    private record Slots(Inventory inventory, ItemStack[] items) { }
}
