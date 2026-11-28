package com.shotzok.economy.shop;

import static org.junit.jupiter.api.Assertions.*;
import com.shotzok.economy.money.*;
import com.shotzok.economy.shop.MoneyShopJournal.Purchase;
import com.shotzok.economy.shop.MoneyShopJournal.Stage;
import java.io.IOException;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

class MoneyShopPurchasesTest {
    private static final UUID PLAYER = UUID.randomUUID();
    private static final String BEFORE = "a".repeat(64);

    @Test void newPearlOrdersOver16NeverReachStorageOrMoney() throws Exception {
        Fixture f = new Fixture();
        for (int quantity : new int[] {17, 32, 33, 64, 65}) {
            assertThrows(IllegalArgumentException.class,
                    () -> f.coordinator.buy(PLAYER, "ENDER_PEARL", quantity, MoneyAmount.parse("50")));
        }
        assertTrue(f.journal.rows.isEmpty());
        assertTrue(f.port.debits.isEmpty());
        assertEquals(0, f.port.delivered);
    }

    @Test void pearlPurchaseChargesForExactly16AndCanBeRepeated() throws Exception {
        Fixture f = new Fixture();
        for (int order = 1; order <= 2; order++) {
            f.coordinator.buy(PLAYER, "ENDER_PEARL", 16, MoneyAmount.parse("50"));
            assertEquals(16, f.port.debits.getLast().quantity());
            assertEquals(MoneyAmount.parse("800"), f.port.debits.getLast().total());
            f.port.complete(MoneyTransactionStatus.APPLIED);
            assertEquals(order * 16, f.port.delivered);
        }
    }

    @Test void existingOversizedPearlOrdersStillRecoverWithoutLosingPaidItems() throws Exception {
        for (Stage stage : List.of(Stage.PENDING, Stage.PAID, Stage.INTENT)) {
            Fixture f = new Fixture();
            Purchase original = new Purchase(PLAYER, UUID.randomUUID(), "ENDER_PEARL", 64,
                    MoneyAmount.parse("3200"), stage, stage == Stage.INTENT ? BEFORE : "");
            f.journal.save(original);
            f.restart();
            f.coordinator.resume(PLAYER);
            if (stage == Stage.PENDING) {
                assertEquals(original, f.port.debits.getFirst());
                f.port.complete(MoneyTransactionStatus.ALREADY_APPLIED);
            } else {
                assertTrue(f.port.debits.isEmpty());
            }
            f.coordinator.resume(PLAYER);
            assertEquals(64, f.port.delivered);
            assertEquals(Stage.DONE, f.journal.rows.get(PLAYER).stage());
            assertEquals(MoneyAmount.parse("3200"), f.journal.rows.get(PLAYER).total());
        }
    }

    @Test void zeroNegativeAndOver64NeverReachStorageOrMoney() throws Exception {
        Fixture f = new Fixture();
        for (int invalid : new int[] {Integer.MIN_VALUE, -2, -1, 0, 65, Integer.MAX_VALUE}) {
            assertThrows(IllegalArgumentException.class, () -> f.buy(invalid));
        }
        assertTrue(f.journal.rows.isEmpty());
        assertTrue(f.port.debits.isEmpty());
    }

    @Test void fullInventoryDoesNotDebitOrPartiallyDeliver() throws Exception {
        Fixture f = new Fixture();
        f.port.fits = false;
        f.buy(64);
        assertEquals(List.of("inventory-full"), f.port.feedback);
        assertTrue(f.port.debits.isEmpty());
        assertTrue(f.journal.rows.isEmpty());
        assertEquals(0, f.port.delivered);
    }

    @Test void journalFailurePreventsDebit() throws Exception {
        Fixture f = new Fixture();
        f.journal.failStage = Stage.PENDING;
        f.buy(1);
        assertTrue(f.port.debits.isEmpty());
        assertEquals(List.of("recovery-hold"), f.port.feedback);
    }

    @Test void doubleClickChargesOnceAndRepeatPurchaseUsesNewOperation() throws Exception {
        Fixture f = new Fixture();
        f.buy(64);
        Purchase first = f.port.debits.getFirst();
        assertEquals(Stage.PENDING, f.journal.rows.get(PLAYER).stage());
        assertEquals(MoneyAmount.parse("1280"), first.total());
        f.buy(64);
        f.coordinator.resume(PLAYER);
        assertEquals(1, f.port.debits.size());
        f.port.complete(MoneyTransactionStatus.APPLIED);
        assertEquals(64, f.port.delivered);
        assertEquals(Stage.DONE, f.journal.rows.get(PLAYER).stage());
        f.buy(64);
        assertNotEquals(first.operation(), f.port.debits.getLast().operation());
        f.port.complete(MoneyTransactionStatus.APPLIED);
        assertEquals(128, f.port.delivered);
    }

    @Test void insufficientFundsDeliversNothing() throws Exception {
        Fixture f = new Fixture();
        f.buy(8);
        f.port.complete(MoneyTransactionStatus.INSUFFICIENT_FUNDS);
        assertEquals(0, f.port.delivered);
        assertEquals(Stage.DONE, f.journal.rows.get(PLAYER).stage());
        assertEquals(List.of("insufficient-funds"), f.port.feedback);
    }

    @Test void unknownCommitRetriesExactPayloadAfterRestart() throws Exception {
        Fixture f = new Fixture();
        f.buy(9);
        Purchase original = f.port.debits.getFirst();
        f.port.complete(MoneyTransactionStatus.COMMIT_OUTCOME_UNKNOWN);
        assertEquals(0, f.port.delivered);
        f.restart();
        f.coordinator.resume(PLAYER);
        assertEquals(original, f.port.debits.getLast());
        f.port.complete(MoneyTransactionStatus.ALREADY_APPLIED);
        assertEquals(9, f.port.delivered);
        assertEquals(Stage.DONE, f.journal.rows.get(PLAYER).stage());
    }

    @Test void failedDebitExplainsTheWaitOnceAndRetriesTheSameOperation() throws Exception {
        Fixture f = new Fixture();
        f.buy(4);
        Purchase original = f.port.debits.getFirst();
        f.port.response.completeExceptionally(new IllegalStateException("Bank unavailable"));
        assertEquals(List.of("unavailable"), f.port.feedback);
        assertEquals(Stage.PENDING, f.journal.rows.get(PLAYER).stage());
        f.coordinator.resume(PLAYER);
        f.port.complete(MoneyTransactionStatus.STORAGE_UNAVAILABLE);
        assertEquals(List.of("unavailable"), f.port.feedback); // Not repeated on every retry.
        f.coordinator.resume(PLAYER);
        assertEquals(original, f.port.debits.getLast());
        f.port.complete(MoneyTransactionStatus.APPLIED);
        assertEquals(4, f.port.delivered);
        assertEquals(List.of("unavailable", "success"), f.port.feedback);
    }

    @Test void disconnectAfterDebitKeepsPaidEntitlementUntilJoin() throws Exception {
        Fixture f = new Fixture();
        f.buy(32);
        f.port.online = false;
        f.port.complete(MoneyTransactionStatus.APPLIED);
        assertEquals(Stage.PAID, f.journal.rows.get(PLAYER).stage());
        f.restart();
        f.coordinator.resume(PLAYER);
        assertEquals(0, f.port.delivered);
        f.port.online = true;
        f.coordinator.resume(PLAYER);
        assertEquals(32, f.port.delivered);
        assertEquals(1, f.port.debits.size());
    }

    @Test void inventoryFillingDuringDebitRetainsPaidOrderUntilItFits() throws Exception {
        Fixture f = new Fixture();
        f.buy(16);
        f.port.fits = false;
        f.port.complete(MoneyTransactionStatus.APPLIED);
        assertEquals(0, f.port.delivered);
        assertEquals(Stage.PAID, f.journal.rows.get(PLAYER).stage());
        f.port.fits = true;
        f.coordinator.resume(PLAYER);
        assertEquals(16, f.port.delivered);
        assertEquals(1, f.port.debits.size());
    }

    @Test void paidOrderThatDoesNotFitExplainsOnceUntilRejoin() throws Exception {
        Fixture f = new Fixture();
        f.buy(16);
        f.port.fits = false;
        f.port.complete(MoneyTransactionStatus.APPLIED);
        assertEquals(List.of("inventory-full"), f.port.feedback);
        for (int retry = 0; retry < 5; retry++) {
            f.coordinator.resume(PLAYER); // The five-second recovery timer.
        }
        assertEquals(List.of("inventory-full"), f.port.feedback);
        f.coordinator.playerLeft(PLAYER);
        f.coordinator.resume(PLAYER);
        f.coordinator.resume(PLAYER);
        assertEquals(List.of("inventory-full", "inventory-full"), f.port.feedback);
        f.port.fits = true;
        f.coordinator.resume(PLAYER);
        assertEquals(16, f.port.delivered);
        assertEquals(List.of("inventory-full", "inventory-full", "success"), f.port.feedback);
        assertEquals(1, f.port.debits.size());
    }

    @Test void completionJournalFailureDoesNotDuplicateSavedItemsOnRestart() throws Exception {
        Fixture f = new Fixture();
        f.buy(64);
        f.journal.failStage = Stage.DONE;
        f.port.complete(MoneyTransactionStatus.APPLIED);
        assertEquals(64, f.port.delivered);
        assertEquals(Stage.INTENT, f.journal.rows.get(PLAYER).stage());
        f.journal.failStage = null;
        f.restart();
        f.coordinator.resume(PLAYER);
        assertEquals(64, f.port.delivered);
        assertEquals(1, f.port.debits.size());
        assertEquals(Stage.DONE, f.journal.rows.get(PLAYER).stage());
        assertTrue(f.port.saves >= 2);
    }

    @Test void preparedDeliveryWithUnchangedInventoryRecoversOnce() throws Exception {
        Fixture f = new Fixture();
        Purchase intent = purchase(Stage.INTENT);
        f.journal.save(intent);
        f.restart();
        f.coordinator.resume(PLAYER);
        f.coordinator.resume(PLAYER);
        assertEquals(9, f.port.delivered);
        assertTrue(f.port.debits.isEmpty());
    }

    @Test void ambiguousInventoryProofNeverGrantsOrChargesAgain() throws Exception {
        Fixture f = new Fixture();
        f.journal.save(purchase(Stage.INTENT));
        f.port.hash = "b".repeat(64);
        f.restart();
        f.coordinator.resume(PLAYER);
        f.coordinator.resume(PLAYER);
        assertEquals(0, f.port.delivered);
        assertTrue(f.port.debits.isEmpty());
        assertEquals(List.of("recovery-hold"), f.port.feedback);
        assertEquals(Stage.INTENT, f.journal.rows.get(PLAYER).stage());
    }

    @Test void shutdownDoesNotDeliverAndRestartReusesAcceptedOperation() throws Exception {
        Fixture f = new Fixture();
        f.buy(9);
        f.coordinator.close();
        f.port.complete(MoneyTransactionStatus.APPLIED);
        assertEquals(0, f.port.delivered);
        f.restart();
        f.coordinator.resume(PLAYER);
        f.port.complete(MoneyTransactionStatus.ALREADY_APPLIED);
        assertEquals(9, f.port.delivered);
        assertEquals(f.port.debits.getFirst(), f.port.debits.getLast());
    }

    @Test void deliveryStaysBlockedUntilPlayerdataReadBackAcknowledgesIt() throws Exception {
        Fixture f = new Fixture();
        f.port.verification = new CompletableFuture<>();
        f.buy(9);
        assertFalse(f.coordinator.inventoryBlocked(PLAYER));
        f.port.complete(MoneyTransactionStatus.APPLIED);
        assertEquals(9, f.port.delivered);
        assertEquals(Stage.INTENT, f.journal.rows.get(PLAYER).stage());
        assertTrue(f.coordinator.inventoryBlocked(PLAYER));
        f.buy(9);
        assertEquals(1, f.port.debits.size());
        f.port.verification.complete(true);
        assertFalse(f.coordinator.inventoryBlocked(PLAYER));
        assertEquals(Stage.DONE, f.journal.rows.get(PLAYER).stage());
    }

    @Test void swallowedPlayerSaveFailureHoldsIntentWithoutAnotherGrant() throws Exception {
        Fixture f = new Fixture();
        f.port.verification = CompletableFuture.completedFuture(false);
        f.buy(9);
        f.port.complete(MoneyTransactionStatus.APPLIED);
        assertEquals(Stage.INTENT, f.journal.rows.get(PLAYER).stage());
        assertTrue(f.coordinator.inventoryBlocked(PLAYER));
        f.coordinator.resume(PLAYER);
        assertEquals(9, f.port.delivered);
        assertEquals(1, f.port.debits.size());
        assertEquals(List.of("recovery-hold"), f.port.feedback);
    }

    private static Purchase purchase(Stage stage) {
        return new Purchase(PLAYER, UUID.randomUUID(), "OBSIDIAN", 9, MoneyAmount.parse("180"), stage, BEFORE);
    }

    private static final class Fixture {
        final Journal journal = new Journal();
        final Port port = new Port();
        MoneyShopPurchases coordinator;
        Fixture() throws IOException { restart(); }
        void restart() throws IOException {
            if (coordinator != null) coordinator.close();
            coordinator = new MoneyShopPurchases(journal, port, Runnable::run);
        }
        void buy(int quantity) { coordinator.buy(PLAYER, "OBSIDIAN", quantity, MoneyAmount.parse("20")); }
    }

    private static final class Journal implements MoneyShopPurchases.Journal {
        final Map<UUID, Purchase> rows = new HashMap<>();
        Stage failStage;
        public Map<UUID, Purchase> load() {
            Map<UUID, Purchase> result = new HashMap<>(rows);
            result.values().removeIf(p -> p.stage() == Stage.DONE);
            return result;
        }
        public void save(Purchase purchase) throws IOException {
            if (purchase.stage() == failStage) throw new IOException("Injected journal failure");
            rows.put(purchase.player(), purchase);
        }
    }

    private static final class Port implements MoneyShopPurchases.Port {
        boolean online = true;
        boolean fits = true;
        int delivered;
        int saves;
        String hash = BEFORE;
        UUID receipt;
        final List<Purchase> debits = new ArrayList<>();
        final List<String> feedback = new ArrayList<>();
        CompletableFuture<MoneyTransactionResult> response;
        CompletableFuture<Boolean> verification = CompletableFuture.completedFuture(true);
        public boolean online(UUID player) { return online; }
        public boolean fits(Purchase purchase) { return fits; }
        public String inventoryHash(UUID player) { return hash; }
        public boolean hasReceipt(Purchase purchase) { return purchase.operation().equals(receipt); }
        public void deliverAndSave(Purchase purchase) { delivered += purchase.quantity(); receipt = purchase.operation(); saves++; }
        public void savePlayer(UUID player) { saves++; }
        public CompletableFuture<Boolean> verifyDelivery(Purchase purchase) { return verification; }
        public CompletableFuture<MoneyTransactionResult> debit(Purchase purchase) {
            debits.add(purchase);
            return response = new CompletableFuture<>();
        }
        void complete(MoneyTransactionStatus status) {
            response.complete(new MoneyTransactionResult(debits.getLast().operation(), status, status, Instant.now(), ""));
        }
        public void feedback(UUID player, String key, Purchase purchase) { feedback.add(key); }
        public void failure(UUID player, Exception failure) { }
    }
}
