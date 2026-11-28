package com.shotzok.economy.bank;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CashTransfersTest {
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"BANK_TAX_RESERVED,tax-reserved", "INSUFFICIENT_FUNDS,insufficient-funds"})
    void rejectedWithdrawalExplainsTaxSeparatelyAndNeverChangesInventory(String reason, String message) {
        var store = mock(BankPersistenceService.class); var port = mock(CashTransfers.Port.class); var plan = plan();
        when(port.ready(plan.player())).thenReturn(true);
        when(store.prepareCash(plan)).thenReturn(CompletableFuture.completedFuture(new CashResult(CashResult.State.REJECTED, reason)));
        var transfers = new CashTransfers(store, port, Runnable::run);
        assertFalse(transfers.exchange(plan, false).join());
        assertFalse(transfers.blocked(plan.player())); verify(port).feedback(plan.player(), message);
        verify(port, never()).applyAndSave(any()); verify(store, never()).completeCash(any(), any(), any());
    }

    @Test void neverWritesInventoryBeforeDatabaseIntentAndNeverCompletesBeforeDiskProof() {
        var store = mock(BankPersistenceService.class); var port = mock(CashTransfers.Port.class);
        CashPlan plan = plan();
        when(port.ready(plan.player())).thenReturn(true); when(port.inventory(plan.player())).thenReturn(plan.before());
        var prepare = new CompletableFuture<CashResult>(); var disk = new CompletableFuture<Boolean>();
        when(store.prepareCash(plan)).thenReturn(prepare); when(port.verify(plan)).thenReturn(disk);
        var commit = new CompletableFuture<CashResult>();
        when(store.completeCash(eq(plan.operation()), eq(plan.player()), any())).thenReturn(commit);
        var transfers = new CashTransfers(store, port, Runnable::run);
        transfers.begin(plan);
        assertTrue(transfers.blocked(plan.player())); verify(port, never()).applyAndSave(any());
        prepare.complete(new CashResult(CashResult.State.PREPARED, ""));
        verify(port).applyAndSave(plan); verify(store, never()).completeCash(any(), any(), any());
        disk.complete(true);
        verify(store).completeCash(eq(plan.operation()), eq(plan.player()), aryEq(plan.hash()));
        verify(port, never()).completed(any(), anyBoolean());
        commit.complete(new CashResult(CashResult.State.COMPLETED, ""));
        verify(port).completed(plan, true);
        assertFalse(transfers.blocked(plan.player()));
    }

    @Test void restartWithReceiptVerifiesWithoutDeliveringCashAgain() {
        var store = mock(BankPersistenceService.class); var port = mock(CashTransfers.Port.class); CashPlan plan = plan();
        when(store.pendingCash(plan.player())).thenReturn(CompletableFuture.completedFuture(Optional.of(plan)));
        when(port.ready(plan.player())).thenReturn(true); when(port.hasReceipt(plan)).thenReturn(true);
        when(port.verify(plan)).thenReturn(CompletableFuture.completedFuture(true));
        when(store.completeCash(eq(plan.operation()), eq(plan.player()), any())).thenReturn(CompletableFuture.completedFuture(new CashResult(CashResult.State.COMPLETED, "")));
        var transfers = new CashTransfers(store, port, Runnable::run); transfers.recover(plan.player());
        verify(port, never()).applyAndSave(any()); verify(port).save(plan.player());
        assertFalse(transfers.blocked(plan.player()));
        transfers.recover(plan.player()); verify(store, times(1)).pendingCash(plan.player());
        verify(port, times(1)).completed(plan, true);
    }

    @Test void awaitedSellCashExchangeDoesNotAnnounceAnExtraWithdrawal() {
        var store = mock(BankPersistenceService.class); var port = mock(CashTransfers.Port.class); CashPlan plan = plan();
        when(port.ready(plan.player())).thenReturn(true);
        when(port.inventory(plan.player())).thenReturn(plan.before());
        when(port.verify(plan)).thenReturn(CompletableFuture.completedFuture(true));
        when(store.prepareCash(plan)).thenReturn(CompletableFuture.completedFuture(new CashResult(CashResult.State.PREPARED, "")));
        when(store.completeCash(eq(plan.operation()), eq(plan.player()), any()))
                .thenReturn(CompletableFuture.completedFuture(new CashResult(CashResult.State.COMPLETED, "")));
        var transfers = new CashTransfers(store, port, Runnable::run);
        assertTrue(transfers.exchange(plan, false).join());
        verify(port).completed(plan, false);
        verify(port, never()).completed(plan, true);
    }

    @Test void ambiguousInventoryAndFailedSaveStayHeldWithoutGuessing() {
        var store = mock(BankPersistenceService.class); var port = mock(CashTransfers.Port.class); CashPlan plan = plan();
        when(store.pendingCash(plan.player())).thenReturn(CompletableFuture.completedFuture(Optional.of(plan)));
        when(port.ready(plan.player())).thenReturn(true); when(port.inventory(plan.player())).thenReturn(new byte[]{3});
        var transfers = new CashTransfers(store, port, Runnable::run); transfers.recover(plan.player());
        verify(port, never()).applyAndSave(any()); verify(store, never()).completeCash(any(), any(), any());
        assertTrue(transfers.blocked(plan.player())); verify(port).feedback(plan.player(), "recovery-hold");
    }

    @Test void failedDiskReadNeverCreditsOrUnlocks() {
        var store = mock(BankPersistenceService.class); var port = mock(CashTransfers.Port.class); CashPlan plan = plan();
        when(store.pendingCash(plan.player())).thenReturn(CompletableFuture.completedFuture(Optional.of(plan)));
        when(port.ready(plan.player())).thenReturn(true); when(port.inventory(plan.player())).thenReturn(plan.before());
        when(port.verify(plan)).thenReturn(CompletableFuture.completedFuture(false));
        var transfers = new CashTransfers(store, port, Runnable::run); transfers.recover(plan.player());
        assertTrue(transfers.blocked(plan.player())); verify(store, never()).completeCash(any(), any(), any());
    }

    @Test void failedPrepareThatNeverCommittedCompletesTheCheckoutAndReleasesThePlayer() {
        var store = mock(BankPersistenceService.class); var port = mock(CashTransfers.Port.class); CashPlan plan = plan();
        when(port.ready(plan.player())).thenReturn(true);
        when(store.prepareCash(plan)).thenReturn(CompletableFuture.failedFuture(new IllegalStateException("ROUTING_CONFLICT")));
        var lookup = new CompletableFuture<Optional<CashOperation>>();
        when(store.cashOperation(plan.operation())).thenReturn(lookup);
        when(store.pendingCash(plan.player())).thenReturn(CompletableFuture.completedFuture(Optional.empty()));
        var transfers = new CashTransfers(store, port, Runnable::run);
        var result = transfers.exchange(plan, false);
        assertFalse(result.isDone()); assertTrue(transfers.blocked(plan.player()));
        transfers.recover(plan.player());
        assertFalse(result.isDone()); assertTrue(transfers.blocked(plan.player())); // Unknown until storage answers.
        lookup.complete(Optional.empty());
        assertFalse(result.join()); assertFalse(transfers.blocked(plan.player()));
        verify(port).feedback(plan.player(), "unavailable"); verify(port, never()).applyAndSave(any());
    }

    @Test void failedPrepareThatDidCommitResumesTheExactPlan() {
        var store = mock(BankPersistenceService.class); var port = mock(CashTransfers.Port.class); CashPlan plan = plan();
        when(port.ready(plan.player())).thenReturn(true); when(port.inventory(plan.player())).thenReturn(plan.before());
        when(store.prepareCash(plan)).thenReturn(CompletableFuture.failedFuture(new IllegalStateException("BANK_OUTCOME_UNKNOWN")));
        when(store.cashOperation(plan.operation())).thenReturn(CompletableFuture.completedFuture(
                Optional.of(new CashOperation(plan, new CashResult(CashResult.State.PREPARED, "")))));
        when(port.verify(plan)).thenReturn(CompletableFuture.completedFuture(true));
        when(store.completeCash(eq(plan.operation()), eq(plan.player()), any()))
                .thenReturn(CompletableFuture.completedFuture(new CashResult(CashResult.State.COMPLETED, "")));
        var transfers = new CashTransfers(store, port, Runnable::run);
        var result = transfers.exchange(plan, false);
        transfers.recover(plan.player());
        assertTrue(result.join()); assertFalse(transfers.blocked(plan.player())); verify(port).applyAndSave(plan);
    }

    @Test void failedPrepareLookupKeepsThePlayerBlocked() {
        var store = mock(BankPersistenceService.class); var port = mock(CashTransfers.Port.class); CashPlan plan = plan();
        when(port.ready(plan.player())).thenReturn(true);
        when(store.prepareCash(plan)).thenReturn(CompletableFuture.failedFuture(new IllegalStateException("QUEUE_FULL")));
        when(store.cashOperation(plan.operation())).thenReturn(CompletableFuture.failedFuture(new IllegalStateException("down")));
        var transfers = new CashTransfers(store, port, Runnable::run);
        var result = transfers.exchange(plan, false);
        transfers.recover(plan.player()); transfers.recover(plan.player());
        assertFalse(result.isDone()); assertTrue(transfers.blocked(plan.player()));
        verify(store, times(2)).cashOperation(plan.operation()); verify(store, never()).pendingCash(any());
    }

    @Test void bankThatFailedToStartTreatsEveryCheckoutAsBankOnly() {
        var bank = new ShotzokBankModule(mock(com.shotzok.core.ShotzokCorePlugin.class), mock(com.shotzok.economy.money.ShotzokMoneyModule.class));
        var checkout = new CashCheckout(UUID.randomUUID(), UUID.randomUUID(), CashCheckout.Kind.SHOP, 25_000, "OBSIDIAN", 1, null, 0);
        var funded = bank.checkout(checkout);
        assertTrue(funded.isDone()); assertTrue(funded.join()); assertFalse(bank.blocked(checkout.player()));
    }

    private static byte[] aryEq(byte[] bytes) { return org.mockito.AdditionalMatchers.aryEq(bytes); }
    private static CashPlan plan() {
        return new CashPlan(UUID.randomUUID(), UUID.randomUUID(), CashPlan.Kind.WITHDRAW,
                List.of(), List.of(CashToken.issue(100_000, 3)), new byte[]{1}, new byte[]{2});
    }
}
