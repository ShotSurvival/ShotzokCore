package com.shotzok.economy.bank;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.money.ShotzokMoneyModule;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class BankCheckoutMenuTest {
    @BeforeAll static void bootstrap() { PaperRegistryTestBootstrap.install(); }

    @ParameterizedTest
    @EnumSource(FundingPreferences.Mode.class)
    void shopFundingKeepsThePurchaseScreenAndLimitsTheInventoryExceptionToItsActiveCheckout(
            FundingPreferences.Mode mode) throws Exception {
        var plugin = mock(ShotzokCorePlugin.class);
        when(plugin.isEnabled()).thenReturn(true);
        var module = new ShotzokBankModule(plugin, mock(ShotzokMoneyModule.class));
        var store = mock(BankPersistenceService.class);
        var transfers = mock(CashTransfers.class);
        field(module, "active", true);
        field(module, "store", store);
        field(module, "transfers", transfers);
        UUID id = UUID.randomUUID();
        var player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(id);
        when(player.isOnline()).thenReturn(true);
        var inventory = mock(PlayerInventory.class);
        when(player.getInventory()).thenReturn(inventory);
        var bill = mock(ItemStack.class);
        when(bill.clone()).thenReturn(bill);
        when(inventory.getStorageContents()).thenReturn(new ItemStack[]{bill});
        var top = mock(Inventory.class);
        when(top.getType()).thenReturn(InventoryType.CHEST);
        var view = mock(InventoryView.class);
        when(view.getTopInventory()).thenReturn(top);
        when(player.getOpenInventory()).thenReturn(view);
        when(plugin.hasShopPurchaseView(id)).thenReturn(true);
        var checkout = new CashCheckout(UUID.randomUUID(), id, CashCheckout.Kind.SHOP,
                25_000, "OBSIDIAN", 1, null, 0);
        when(store.cashOperation(checkout.cashOperation())).thenReturn(CompletableFuture.completedFuture(Optional.empty()));
        when(store.checkoutRecorded(checkout.operation())).thenReturn(CompletableFuture.completedFuture(false));
        var exchange = new CompletableFuture<Boolean>();
        when(transfers.exchange(any(), eq(false))).thenReturn(exchange);
        var scheduler = mock(BukkitScheduler.class);
        when(scheduler.runTask(eq(plugin), any(Runnable.class))).thenAnswer(call -> {
            ((Runnable) call.getArgument(1)).run(); return null;
        });
        var constructor = Class.forName(ShotzokBankModule.class.getName() + "$TransferPort")
                .getDeclaredConstructor(ShotzokBankModule.class);
        constructor.setAccessible(true);
        var port = (CashTransfers.Port) constructor.newInstance(module);
        var claims = List.of(CashToken.issue(100_000, 1));
        try (var bukkit = mockStatic(Bukkit.class);
             var preferences = mockStatic(FundingPreferences.class);
             var cash = mockStatic(CashItems.class);
             var stacks = mockStatic(ItemStack.class)) {
            bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
            bukkit.when(() -> Bukkit.getPlayer(id)).thenReturn(player);
            preferences.when(() -> FundingPreferences.get(player, CashCheckout.Kind.SHOP)).thenReturn(mode);
            cash.when(() -> CashItems.marked(bill)).thenReturn(true);
            cash.when(() -> CashItems.claims(bill)).thenReturn(Optional.of(claims));
            cash.when(() -> CashItems.validAmount(bill, claims)).thenReturn(true);
            cash.when(() -> CashItems.physical(bill)).thenReturn(true);
            stacks.when(() -> ItemStack.serializeItemsAsBytes(any(ItemStack[].class))).thenAnswer(call ->
                    ((ItemStack[]) call.getArgument(0))[0] == null ? new byte[]{2} : new byte[]{1});

            assertFalse(port.ready(id), "An idle shop screen cannot admit unrelated cash recovery");
            var result = module.checkout(checkout);
            verify(player, never()).closeInventory();
            assertSame(top, player.getOpenInventory().getTopInventory());
            if (mode == FundingPreferences.Mode.BANK) {
                assertTrue(result.join());
                verify(transfers, never()).exchange(any(), anyBoolean());
            } else {
                verify(transfers).exchange(argThat(plan -> plan.checkout().equals(checkout)
                        && plan.inputs().equals(claims)), eq(false));
                assertFalse(result.isDone());
                assertTrue(module.blocked(id));
                assertTrue(port.ready(id), "Cash removal can proceed without closing the owned purchase view");
                when(plugin.hasShopPurchaseView(id)).thenReturn(false);
                assertFalse(port.ready(id), "A different GUI or world container must still defer cash writes");
                when(plugin.hasShopPurchaseView(id)).thenReturn(true);
                when(plugin.hasEventInventory(id)).thenReturn(true);
                assertFalse(port.ready(id), "Event ownership is never bypassed");
                when(plugin.hasEventInventory(id)).thenReturn(false);
                when(plugin.hasShopInventoryTransfer(id)).thenReturn(true);
                assertFalse(port.ready(id), "The product-delivery barrier is never bypassed");
                when(plugin.hasShopInventoryTransfer(id)).thenReturn(false);
                when(plugin.hasSellInventoryTransfer(id)).thenReturn(true);
                assertFalse(port.ready(id));
                when(plugin.hasSellInventoryTransfer(id)).thenReturn(false);
                exchange.complete(true);
                assertTrue(result.join());
            }
            assertFalse(module.blocked(id));
            assertFalse(port.ready(id), "The exception ends with checkout completion");
            verify(player, never()).closeInventory();
            verify(player, never()).openInventory(any(Inventory.class));
        }
    }

    private static void field(Object target, String name, Object value) throws Exception {
        var field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
