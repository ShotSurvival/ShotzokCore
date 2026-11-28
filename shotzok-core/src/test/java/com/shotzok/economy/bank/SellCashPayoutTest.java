package com.shotzok.economy.bank;

import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.sell.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.*;
import org.mockito.MockedStatic;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SellCashPayoutTest {
    @BeforeAll static void registry() { PaperRegistryTestBootstrap.install(); }

    @Test void onlySalesStrictlyAboveThresholdConvertAndOnlyWholeBills() throws Exception {
        try (var f = new Fixture()) {
            f.sell(99_999); f.sell(100_000);
            verifyNoInteractions(f.store);
            var event = f.sell(250_037);
            var plan = f.plan();
            assertEquals(200_000, plan.valueCents());
            assertEquals(2, plan.outputs().size());
            assertEquals(ShotzokBankModule.sellPayoutOperation(event.saleId()), plan.operation());
            assertEquals(CashPlan.Kind.WITHDRAW, plan.kind());
        }
    }

    @Test void oldBankBalanceNeverIncreasesTheCashPayout() throws Exception {
        try (var f = new Fixture()) {
            f.balance(90_000_000); f.sell(100_001);
            assertEquals(100_000, f.plan().valueCents());
        }
    }

    @Test void payoutCompletionWaitsForTheDurableCashExchange() throws Exception {
        try (var f = new Fixture()) {
            var commit = new CompletableFuture<Boolean>();
            when(f.h.transfers.exchange(any(), eq(false))).thenReturn(commit);
            var receipt = f.sell(250_000);
            var completion = f.h.module.paySellCash(receipt);
            assertFalse(completion.isDone());
            verify(f.h.transfers, times(1)).exchange(any(), eq(false));
            commit.complete(true);
            assertTrue(completion.join());
        }
    }

    @Test void inventoryCapacityKeepsExcessInBankAndTopsUpExistingBills() throws Exception {
        try (var f = new Fixture()) {
            var stone = mock(ItemStack.class); when(stone.getType()).thenReturn(Material.STONE);
            when(stone.clone()).thenReturn(stone); Arrays.fill(f.h.items, stone);
            f.sell(600_000); verify(f.h.transfers, never()).exchange(any(), anyBoolean());
            var existing = CashStacksTest.physical(CashStacksTest.bills(63));
            when(existing.clone()).thenReturn(existing); f.h.items[5] = existing;
            f.sell(600_000);
            assertEquals(100_000, f.plan().valueCents());
            assertEquals(64, f.h.after()[5].getAmount());
        }
    }

    @Test void simultaneousAndReplayedNotificationsCannotWithdrawTwice() throws Exception {
        try (var f = new Fixture()) {
            var lookup = new CompletableFuture<Optional<CashOperation>>();
            when(f.store.cashOperation(any())).thenReturn(lookup);
            var event = f.sell(250_000); f.h.module.paySellCash(event);
            verify(f.store, times(1)).cashOperation(any());
            lookup.complete(Optional.empty());
            var plan = f.plan();
            when(f.store.cashOperation(any())).thenReturn(CompletableFuture.completedFuture(Optional.of(
                    new CashOperation(plan, new CashResult(CashResult.State.COMPLETED, "")))));
            f.h.module.paySellCash(event);
            verify(f.h.transfers, times(1)).exchange(any(), eq(false));
        }
    }

    @Test void disabledSettingBusyPlayerAndDisabledBankKeepSaleBanked() throws Exception {
        try (var f = new Fixture()) {
            when(f.h.plugin.sellCashPayoutEnabled(any())).thenReturn(false); f.sell(500_000);
            when(f.h.plugin.sellCashPayoutEnabled(any())).thenReturn(true);
            when(f.h.plugin.hasSellInventoryTransfer(any())).thenReturn(true); f.sell(500_000);
            when(f.h.plugin.hasSellInventoryTransfer(any())).thenReturn(false);
            f.h.module.config().yaml().set("enabled", false); f.sell(500_000);
            verifyNoInteractions(f.store); verify(f.h.transfers, never()).exchange(any(), anyBoolean());
        }
    }

    @Test void disconnectOrOptOutDuringLookupCannotTouchInventory() throws Exception {
        for (boolean disconnect : new boolean[]{false, true}) try (var f = new Fixture()) {
            var lookup = new CompletableFuture<Optional<CashOperation>>();
            when(f.store.cashOperation(any())).thenReturn(lookup); f.sell(500_000);
            if (disconnect) when(f.h.player.isOnline()).thenReturn(false);
            else when(f.h.plugin.sellCashPayoutEnabled(any())).thenReturn(false);
            lookup.complete(Optional.empty());
            verify(f.h.transfers, never()).exchange(any(), anyBoolean());
        }
    }

    @Test void failedLookupAndInsufficientAvailableBalanceDoNotCreateCash() throws Exception {
        try (var f = new Fixture()) {
            when(f.store.cashOperation(any())).thenReturn(CompletableFuture.failedFuture(new IllegalStateException("unavailable")));
            f.sell(500_000); verify(f.h.transfers, never()).exchange(any(), anyBoolean());
            when(f.store.cashOperation(any())).thenReturn(CompletableFuture.completedFuture(Optional.empty()));
            f.balance(99_999); f.sell(500_000); verify(f.h.transfers, never()).exchange(any(), anyBoolean());
            f.balance(200_000); f.sell(500_000); assertEquals(200_000, f.plan().valueCents());
        }
    }

    private static final class Fixture implements AutoCloseable {
        final BankTransfersTest.Harness h = new BankTransfersTest.Harness();
        final BankPersistenceService store = mock(BankPersistenceService.class);
        final MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);
        Fixture() throws Exception {
            var field = ShotzokBankModule.class.getDeclaredField("store"); field.setAccessible(true); field.set(h.module, store);
            when(h.plugin.isEnabled()).thenReturn(true); when(h.plugin.sellCashPayoutEnabled(any())).thenReturn(true);
            bukkit.when(() -> Bukkit.getPlayer(h.player.getUniqueId())).thenReturn(h.player);
            var scheduler = mock(BukkitScheduler.class); bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
            doAnswer(call -> { ((Runnable) call.getArgument(1)).run(); return null; })
                    .when(scheduler).runTask(eq(h.plugin), any(Runnable.class));
            when(store.cashOperation(any())).thenReturn(CompletableFuture.completedFuture(Optional.empty()));
            when(h.transfers.exchange(any(), eq(false))).thenReturn(CompletableFuture.completedFuture(true));
            balance(1_000_000);
        }
        void balance(long amount) {
            var snapshot = new BankSnapshot(h.player.getUniqueId(), amount, 0, amount, 0, Long.MAX_VALUE);
            when(store.bankSnapshot(any())).thenReturn(CompletableFuture.completedFuture(snapshot));
        }
        CashPlan plan() {
            var argument = org.mockito.ArgumentCaptor.forClass(CashPlan.class);
            verify(h.transfers).exchange(argument.capture(), eq(false)); return argument.getValue();
        }
        CompletedSellReceipt sell(long amount) {
            var total = MoneyAmount.ofCents(amount);
            var event = new CompletedSellReceipt(1, UUID.randomUUID(), UUID.randomUUID(),
                    UUID.randomUUID(), h.player.getUniqueId(), total,
                    List.of(new CompletedSellReceipt.Line("minecraft:stone", 1, total)),
                    new byte[32], "c".repeat(64), Instant.now(), new byte[32]);
            h.module.paySellCash(event); return event;
        }
        public void close() { bukkit.close(); h.close(); }
    }
}
