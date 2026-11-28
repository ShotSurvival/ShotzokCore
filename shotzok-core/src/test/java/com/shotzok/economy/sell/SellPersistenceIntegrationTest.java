package com.shotzok.economy.sell;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.bank.CashPlan;
import com.shotzok.economy.bank.CashToken;
import com.shotzok.economy.bank.CashResult;
import com.shotzok.economy.money.MoneyBalanceStatus;
import com.shotzok.economy.money.MoneyMetadata;
import com.shotzok.economy.money.MoneyServiceState;
import com.shotzok.economy.money.MoneySystemAccount;
import com.shotzok.economy.money.MoneyTransactionReason;
import com.shotzok.economy.money.MoneyTransactionStatus;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.bukkit.Material;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SellPersistenceIntegrationTest {
    private static final String CATALOGUE = "c".repeat(64);

    @TempDir
    Path temporaryDirectory;

    @BeforeAll
    static void installPaperRegistry() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void saleCashSurvivesRestartAndRedeemsWithoutDuplicatingTheReceiptOrBalance() throws Exception {
        try (var fixture = SellPersistenceTestFixture.ready(temporaryDirectory)) {
            byte[] bytes = {1, 2, 3};
            var item = new SellPreparedItem(0, 10, 7, Material.STONE, 2, bytes,
                    SellPayloadCodec.sha256(bytes), MoneyAmount.ofCents(125_019), MoneyAmount.ofCents(250_038));
            var sale = new SellPreparedSale(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                    UUID.randomUUID(), CATALOGUE, List.of(item));
            SellPersistenceTestFixture.await(fixture.sells().prepare(sale));
            SellPersistenceTestFixture.await(fixture.sells().transition(sale.saleId(), SellSagaState.PREPARED,
                    SellSagaState.ESCROWED, barrierProof(sale, SellSagaState.ESCROWED), ""));
            assertEquals(SellStorageStatus.APPLIED,
                    SellPersistenceTestFixture.await(fixture.sells().settleEscrowed(sale.saleId())).status());
            var receipt = SellPersistenceTestFixture.await(fixture.sells().receipt(sale.saleId())).orElseThrow();
            var payout = new CashPlan(UUID.randomUUID(), sale.playerId(), CashPlan.Kind.WITHDRAW,
                    List.of(), List.of(CashToken.issue(100_000, 1), CashToken.issue(100_000, 1)),
                    new byte[]{1}, new byte[]{2});
            assertTrue(SellPersistenceTestFixture.await(fixture.money().prepareCash(payout)).prepared());
            assertEquals(50_038, SellPersistenceTestFixture.await(fixture.money().bankSnapshot(sale.playerId())).balanceCents());

            assertTrue(fixture.restart().storageHealthy());
            var pending = SellPersistenceTestFixture.await(fixture.money().pendingCash(sale.playerId())).orElseThrow();
            assertArrayEquals(payout.encode(), pending.encode());
            assertEquals(CashResult.State.COMPLETED, SellPersistenceTestFixture.await(fixture.money()
                    .completeCash(payout.operation(), sale.playerId(), payout.hash())).state());
            assertEquals(CashResult.State.COMPLETED,
                    SellPersistenceTestFixture.await(fixture.money().prepareCash(payout)).state());
            assertEquals(SellStorageStatus.ALREADY_APPLIED,
                    SellPersistenceTestFixture.await(fixture.sells().settleEscrowed(sale.saleId())).status());
            assertEquals(50_038, SellPersistenceTestFixture.await(fixture.money().bankSnapshot(sale.playerId())).balanceCents());

            for (var bill : payout.outputs()) {
                var deposit = new CashPlan(UUID.randomUUID(), sale.playerId(), CashPlan.Kind.DEPOSIT,
                        List.of(bill), List.of(), new byte[]{2}, new byte[]{3});
                assertTrue(SellPersistenceTestFixture.await(fixture.money().prepareCash(deposit)).prepared());
                assertEquals(CashResult.State.COMPLETED, SellPersistenceTestFixture.await(fixture.money()
                        .completeCash(deposit.operation(), sale.playerId(), deposit.hash())).state());
                SellPersistenceTestFixture.await(fixture.money().completeCash(deposit.operation(), sale.playerId(), deposit.hash()));
            }
            assertEquals(250_038, SellPersistenceTestFixture.await(fixture.money().bankSnapshot(sale.playerId())).balanceCents());
            var receipts = SellPersistenceTestFixture.await(fixture.sells().receipts(sale.playerId(), 0, 100));
            assertEquals(1, receipts.size());
            assertEquals(receipt.total(), receipts.getFirst().total());
            assertArrayEquals(receipt.receiptSha256(), receipts.getFirst().receiptSha256());
        }
    }

    @Test
    void preparePersistsCanonicalSnapshotAndAuditsIdempotentReplayAndConflict() throws Exception {
        try (SellPersistenceTestFixture fixture = SellPersistenceTestFixture.ready(temporaryDirectory)) {
            SellPreparedSale original = sale(UUID.randomUUID(), UUID.randomUUID(), 1);

            SellStorageResult applied = SellPersistenceTestFixture.await(
                    fixture.sells().prepare(original));
            SellStorageResult replay = SellPersistenceTestFixture.await(
                    fixture.sells().prepare(original));
            SellPreparedSale conflicting = new SellPreparedSale(
                    original.saleId(),
                    UUID.randomUUID(),
                    original.eventId(),
                    original.playerId(),
                    original.priceCatalogFingerprint(),
                    original.items());
            SellStorageResult conflict = SellPersistenceTestFixture.await(
                    fixture.sells().prepare(conflicting));

            assertEquals(SellStorageStatus.APPLIED, applied.status());
            assertPreparedSnapshot(original, applied.saga().orElseThrow());
            assertEquals(SellStorageStatus.ALREADY_APPLIED, replay.status());
            assertEquals(0, replay.saga().orElseThrow().revision());
            assertEquals(SellStorageStatus.CONFLICTING_IDEMPOTENCY_KEY, conflict.status());
            assertEquals("CONFLICTING_IDEMPOTENCY_KEY", conflict.failureCode());
            assertEquals(original.receiptId(), conflict.saga().orElseThrow().receiptId());
            assertNotEquals(
                    SellPayloadCodec.hex(original.requestSha256()),
                    SellPayloadCodec.hex(conflicting.requestSha256()));

            SellSagaSnapshot active = SellPersistenceTestFixture.await(
                    fixture.sells().activeSale(original.playerId())).orElseThrow();
            assertPreparedSnapshot(original, active);
            assertEquals(
                    List.of(original.saleId()),
                    SellPersistenceTestFixture.await(fixture.sells().recoverableSales(10))
                            .stream()
                            .map(SellSagaSnapshot::saleId)
                            .toList());
            assertEquals(1L, fixture.queryLong("SELECT COUNT(*) FROM sell_sagas"));
            assertEquals(1L, fixture.queryLong("SELECT COUNT(*) FROM sell_escrow_items"));
            assertEquals(3L, fixture.queryLong("SELECT COUNT(*) FROM sell_saga_attempts"));
            assertEquals(1L, fixture.queryLong("SELECT COUNT(*) FROM sell_saga_transitions"));
        }
    }

    @Test
    void transitionHonorsBarrierProofExpectedStateAndSettlementOnlyTargets() throws Exception {
        try (SellPersistenceTestFixture fixture = SellPersistenceTestFixture.ready(temporaryDirectory)) {
            SellPreparedSale sale = sale(UUID.randomUUID(), UUID.randomUUID(), 2);
            SellPersistenceTestFixture.await(fixture.sells().prepare(sale));

            SellStorageResult escrowed = SellPersistenceTestFixture.await(fixture.sells().transition(
                    sale.saleId(),
                    SellSagaState.PREPARED,
                    SellSagaState.ESCROWED,
                    barrierProof(sale, SellSagaState.ESCROWED),
                    ""));
            SellStorageResult replay = SellPersistenceTestFixture.await(fixture.sells().transition(
                    sale.saleId(),
                    SellSagaState.PREPARED,
                    SellSagaState.ESCROWED,
                    barrierProof(sale, SellSagaState.ESCROWED),
                    ""));
            SellStorageResult staleExpectation = SellPersistenceTestFixture.await(fixture.sells().transition(
                    sale.saleId(),
                    SellSagaState.PREPARED,
                    SellSagaState.CANCELLED,
                    null,
                    "PLAYER_CANCELLED"));
            SellStorageResult returnPending = SellPersistenceTestFixture.await(fixture.sells().transition(
                    sale.saleId(),
                    SellSagaState.ESCROWED,
                    SellSagaState.RETURN_PENDING,
                    sale.itemManifestSha256(),
                    "RECOVERY_REQUIRED"));

            assertEquals(SellStorageStatus.APPLIED, escrowed.status());
            assertEquals(SellSagaState.ESCROWED, escrowed.saga().orElseThrow().state());
            assertEquals(1, escrowed.saga().orElseThrow().revision());
            assertEquals(SellStorageStatus.ALREADY_APPLIED, replay.status());
            assertEquals(1, replay.saga().orElseThrow().revision());
            assertEquals(SellStorageStatus.ILLEGAL_STATE, staleExpectation.status());
            assertEquals(SellSagaState.ESCROWED, staleExpectation.saga().orElseThrow().state());
            assertEquals(SellStorageStatus.ILLEGAL_STATE, returnPending.status());
            assertEquals(
                    "SETTLEMENT_TRANSITION_REQUIRES_ATOMIC_MONEY_PATH",
                    returnPending.failureCode());
            assertEquals(SellSagaState.ESCROWED, returnPending.saga().orElseThrow().state());
            assertEquals(
                    sale.saleId(),
                    SellPersistenceTestFixture.await(fixture.sells().activeSale(sale.playerId()))
                            .orElseThrow()
                            .saleId());
            assertEquals(2L, fixture.queryLong("SELECT COUNT(*) FROM sell_saga_transitions"));
        }
    }

    @Test
    void playerdataBarrierTransitionsRequireTheExactCanonicalProof() throws Exception {
        try (SellPersistenceTestFixture fixture = SellPersistenceTestFixture.ready(temporaryDirectory)) {
            SellPreparedSale sale = sale(UUID.randomUUID(), UUID.randomUUID(), 22);
            SellPersistenceTestFixture.await(fixture.sells().prepare(sale));

            SellStorageResult missing = SellPersistenceTestFixture.await(fixture.sells().transition(
                    sale.saleId(),
                    SellSagaState.PREPARED,
                    SellSagaState.ESCROWED,
                    null,
                    ""));
            SellStorageResult wrong = SellPersistenceTestFixture.await(fixture.sells().transition(
                    sale.saleId(),
                    SellSagaState.PREPARED,
                    SellSagaState.ESCROWED,
                    new byte[32],
                    ""));
            SellStorageResult applied = SellPersistenceTestFixture.await(fixture.sells().transition(
                    sale.saleId(),
                    SellSagaState.PREPARED,
                    SellSagaState.ESCROWED,
                    barrierProof(sale, SellSagaState.ESCROWED),
                    ""));

            assertEquals(SellStorageStatus.ILLEGAL_STATE, missing.status());
            assertEquals("PLAYERDATA_BARRIER_PROOF_REQUIRED", missing.failureCode());
            assertEquals(SellStorageStatus.ILLEGAL_STATE, wrong.status());
            assertEquals("PLAYERDATA_BARRIER_PROOF_REQUIRED", wrong.failureCode());
            assertEquals(SellStorageStatus.APPLIED, applied.status());
            assertEquals(SellSagaState.ESCROWED, applied.saga().orElseThrow().state());
            assertEquals(2L, fixture.queryLong("SELECT COUNT(*) FROM sell_saga_transitions"));
            assertEquals(MoneyServiceState.READY, fixture.money().state());
        }
    }

    @Test
    void startupIntegrityRejectsAStoredNonCanonicalBarrierProof() throws Exception {
        try (SellPersistenceTestFixture fixture = SellPersistenceTestFixture.ready(temporaryDirectory)) {
            SellPreparedSale sale = sale(UUID.randomUUID(), UUID.randomUUID(), 23);
            SellPersistenceTestFixture.await(fixture.sells().prepare(sale));
            long happenedAt = fixture.queryLong(
                    "SELECT created_at_ms FROM sell_sagas") + 1L;
            fixture.executeSql(
                    """
                    UPDATE sell_sagas
                    SET state = 'ESCROWED', revision = 1, escrowed_at_ms = %d
                    WHERE sale_id = %s
                    """.formatted(happenedAt, blob(uuidBytes(sale.saleId()))));
            fixture.executeSql(
                    """
                    INSERT INTO sell_saga_transitions(
                        sale_id, revision, from_state, to_state, cause_code,
                        proof_sha256, happened_at_ms
                    ) VALUES (
                        %s, 1, 'PREPARED', 'ESCROWED', 'TEST_CORRUPTION',
                        %s, %d
                    )
                    """.formatted(
                            blob(uuidBytes(sale.saleId())),
                            blob(new byte[32]),
                            happenedAt));

            assertEquals(MoneyServiceState.FAILED, fixture.restart().state());
        }
    }

    @Test
    void secondActivePrepareForSamePlayerIsRejectedWithoutPartialRowsOrServiceFailure() throws Exception {
        try (SellPersistenceTestFixture fixture = SellPersistenceTestFixture.ready(temporaryDirectory)) {
            UUID playerId = UUID.randomUUID();
            SellPreparedSale first = sale(UUID.randomUUID(), playerId, 20);
            SellPreparedSale second = sale(UUID.randomUUID(), playerId, 21);
            SellPersistenceTestFixture.await(fixture.sells().prepare(first));

            SellStorageResult rejected = SellPersistenceTestFixture.await(
                    fixture.sells().prepare(second));

            assertEquals(SellStorageStatus.ILLEGAL_STATE, rejected.status());
            assertFalse(rejected.accepted());
            assertEquals(MoneyServiceState.READY, fixture.money().state());
            assertEquals(
                    first.saleId(),
                    SellPersistenceTestFixture.await(fixture.sells().activeSale(playerId))
                            .orElseThrow()
                            .saleId());
            assertTrue(SellPersistenceTestFixture.await(
                    fixture.sells().sale(second.saleId())).isEmpty());
            assertEquals(1L, fixture.queryLong("SELECT COUNT(*) FROM sell_sagas"));
            assertEquals(1L, fixture.queryLong("SELECT COUNT(*) FROM sell_escrow_items"));
            assertEquals(1L, fixture.queryLong("SELECT COUNT(*) FROM sell_saga_attempts"));
        }
    }

    @Test
    void genericTransitionCannotBypassAtomicSettlementStateChanges() throws Exception {
        try (SellPersistenceTestFixture fixture = SellPersistenceTestFixture.ready(temporaryDirectory)) {
            SellPreparedSale sale = sale(UUID.randomUUID(), UUID.randomUUID(), 3);
            SellPersistenceTestFixture.await(fixture.sells().prepare(sale));
            SellPersistenceTestFixture.await(fixture.sells().transition(
                    sale.saleId(),
                    SellSagaState.PREPARED,
                    SellSagaState.ESCROWED,
                    barrierProof(sale, SellSagaState.ESCROWED),
                    ""));

            SellStorageResult completed = SellPersistenceTestFixture.await(fixture.sells().transition(
                    sale.saleId(),
                    SellSagaState.ESCROWED,
                    SellSagaState.COMPLETED,
                    null,
                    ""));
            SellStorageResult returnPending = SellPersistenceTestFixture.await(
                    fixture.sells().transition(
                            sale.saleId(),
                            SellSagaState.ESCROWED,
                            SellSagaState.RETURN_PENDING,
                            null,
                            "MONEY_REJECTED"));

            assertEquals(SellStorageStatus.ILLEGAL_STATE, completed.status());
            assertEquals(
                    "SETTLEMENT_TRANSITION_REQUIRES_ATOMIC_MONEY_PATH",
                    completed.failureCode());
            assertEquals(SellStorageStatus.ILLEGAL_STATE, returnPending.status());
            assertEquals(
                    "SETTLEMENT_TRANSITION_REQUIRES_ATOMIC_MONEY_PATH",
                    returnPending.failureCode());
            assertEquals(SellSagaState.ESCROWED, completed.saga().orElseThrow().state());
            assertEquals(MoneyServiceState.READY, fixture.money().state());
            assertEquals(
                    SellSagaState.ESCROWED,
                    SellPersistenceTestFixture.await(fixture.sells().sale(sale.saleId()))
                            .orElseThrow()
                            .state());
            assertEquals(2L, fixture.queryLong("SELECT COUNT(*) FROM sell_saga_transitions"));
            assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM money_transactions"));
            assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM sell_receipts"));
            assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM sell_outbox"));
        }
    }

    @Test
    void additiveMigrationAndPreparedEscrowSurviveCleanRestart() throws Exception {
        try (SellPersistenceTestFixture fixture = SellPersistenceTestFixture.ready(temporaryDirectory)) {
            assertEquals(
                    2L,
                    fixture.queryLong(
                            "SELECT COUNT(*) FROM money_schema_migrations WHERE version IN (1, 2)"));
            SellPreparedSale sale = sale(UUID.randomUUID(), UUID.randomUUID(), 4);
            SellPersistenceTestFixture.await(fixture.sells().prepare(sale));

            assertEquals(MoneyServiceState.READY, fixture.restart().state());

            SellSagaSnapshot restored = SellPersistenceTestFixture.await(
                    fixture.sells().sale(sale.saleId())).orElseThrow();
            assertPreparedSnapshot(sale, restored);
            assertEquals(
                    sale.saleId(),
                    SellPersistenceTestFixture.await(fixture.sells().activeSale(sale.playerId()))
                            .orElseThrow()
                            .saleId());
            assertEquals(1, SellPersistenceTestFixture.await(
                    fixture.sells().recoverableSales(10)).size());
            assertEquals(1L, fixture.queryLong("SELECT COUNT(*) FROM sell_sagas"));
            assertEquals(1L, fixture.queryLong("SELECT COUNT(*) FROM sell_escrow_items"));
        }
    }

    @Test
    void loweringMaximumTransactionAfterEscrowDurablyRejectsAndReturnsInsteadOfFailingStorage()
            throws Exception {
        var highLimit = SellPersistenceTestFixture.config(1_000L, 1_000L);
        var lowerLimit = SellPersistenceTestFixture.config(1_000L, 25L);
        try (SellPersistenceTestFixture fixture =
                     SellPersistenceTestFixture.ready(temporaryDirectory, highLimit)) {
            SellPreparedSale sale = sale(UUID.randomUUID(), UUID.randomUUID(), 24);
            SellPersistenceTestFixture.await(fixture.sells().prepare(sale));
            SellPersistenceTestFixture.await(fixture.sells().transition(
                    sale.saleId(),
                    SellSagaState.PREPARED,
                    SellSagaState.ESCROWED,
                    barrierProof(sale, SellSagaState.ESCROWED),
                    ""));

            assertEquals(MoneyServiceState.READY, fixture.restart(lowerLimit).state());
            SellStorageResult rejected = SellPersistenceTestFixture.await(
                    fixture.sells().settleEscrowed(sale.saleId()));

            assertEquals(SellStorageStatus.MONEY_REJECTED, rejected.status());
            assertEquals("AMOUNT_LIMIT", rejected.failureCode());
            assertEquals(SellSagaState.RETURN_PENDING, rejected.saga().orElseThrow().state());
            assertEquals(MoneyServiceState.READY, fixture.money().state());
            assertEquals(
                    "REJECTED",
                    fixture.queryString(
                            "SELECT state FROM money_transactions WHERE operation_id = "
                                    + blob(uuidBytes(sale.saleId()))));
            assertEquals(
                    "INVALID_AMOUNT",
                    fixture.queryString(
                            "SELECT result_code FROM money_transactions WHERE operation_id = "
                                    + blob(uuidBytes(sale.saleId()))));
            assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM money_ledger_entries"));
            assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM sell_receipts"));
            assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM sell_outbox"));
            assertEquals(
                    MoneyAmount.ZERO,
                    SellPersistenceTestFixture.await(fixture.money().balance(sale.playerId()))
                            .balance()
                            .orElseThrow());

            SellStorageResult missingProof = SellPersistenceTestFixture.await(
                    fixture.sells().transition(
                            sale.saleId(),
                            SellSagaState.RETURN_PENDING,
                            SellSagaState.RETURNED,
                            null,
                            ""));
            SellStorageResult returned = SellPersistenceTestFixture.await(
                    fixture.sells().transition(
                            sale.saleId(),
                            SellSagaState.RETURN_PENDING,
                            SellSagaState.RETURNED,
                            barrierProof(sale, SellSagaState.RETURNED),
                            ""));
            assertEquals(SellStorageStatus.ILLEGAL_STATE, missingProof.status());
            assertEquals("PLAYERDATA_BARRIER_PROOF_REQUIRED", missingProof.failureCode());
            assertEquals(SellStorageStatus.APPLIED, returned.status());
            assertEquals(SellSagaState.RETURNED, returned.saga().orElseThrow().state());
            assertTrue(SellPersistenceTestFixture.await(
                    fixture.sells().activeSale(sale.playerId())).isEmpty());
            assertEquals(MoneyServiceState.READY, fixture.restart().state());
        }
    }

    @Test
    void projectedBalanceRejectionFinalizesOnceAndMovesEscrowToReturnPending() throws Exception {
        var constrained = SellPersistenceTestFixture.config(100L, 100L);
        try (SellPersistenceTestFixture fixture =
                     SellPersistenceTestFixture.ready(temporaryDirectory, constrained)) {
            SellPreparedSale sale = sale(UUID.randomUUID(), UUID.randomUUID(), 25);
            SellPersistenceTestFixture.await(fixture.sells().prepare(sale));
            var seeded = SellPersistenceTestFixture.await(fixture.money().credit(
                    UUID.randomUUID(),
                    sale.playerId(),
                    MoneySystemAccount.SELL_SOURCE,
                    MoneyAmount.ofCents(75L),
                    MoneyTransactionReason.SELL,
                    MoneyMetadata.empty()));
            assertEquals(MoneyTransactionStatus.APPLIED, seeded.status());
            SellPersistenceTestFixture.await(fixture.sells().transition(
                    sale.saleId(),
                    SellSagaState.PREPARED,
                    SellSagaState.ESCROWED,
                    barrierProof(sale, SellSagaState.ESCROWED),
                    ""));

            SellStorageResult rejected = SellPersistenceTestFixture.await(
                    fixture.sells().settleEscrowed(sale.saleId()));

            assertEquals(SellStorageStatus.MONEY_REJECTED, rejected.status());
            assertEquals("PLAYER_BALANCE_LIMIT", rejected.failureCode());
            assertEquals(SellSagaState.RETURN_PENDING, rejected.saga().orElseThrow().state());
            assertEquals(MoneyServiceState.READY, fixture.money().state());
            assertEquals(
                    "REJECTED",
                    fixture.queryString(
                            "SELECT state FROM money_transactions WHERE operation_id = "
                                    + blob(uuidBytes(sale.saleId()))));
            assertEquals(
                    "BALANCE_LIMIT_EXCEEDED",
                    fixture.queryString(
                            "SELECT result_code FROM money_transactions WHERE operation_id = "
                                    + blob(uuidBytes(sale.saleId()))));
            assertEquals(2L, fixture.queryLong("SELECT COUNT(*) FROM money_transactions"));
            assertEquals(2L, fixture.queryLong("SELECT COUNT(*) FROM money_ledger_entries"));
            assertEquals(
                    MoneyAmount.ofCents(75L),
                    SellPersistenceTestFixture.await(fixture.money().balance(sale.playerId()))
                            .balance()
                            .orElseThrow());
            assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM sell_receipts"));
            assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM sell_outbox"));
        }
    }

    @Test
    void atomicSettlementCreatesOneMoneyCreditReceiptAndReplayableOutboxEvent() throws Exception {
        try (SellPersistenceTestFixture fixture = SellPersistenceTestFixture.ready(temporaryDirectory)) {
            SellPreparedSale sale = sale(UUID.randomUUID(), UUID.randomUUID(), 5);
            SellPersistenceTestFixture.await(fixture.sells().prepare(sale));
            SellPersistenceTestFixture.await(fixture.sells().transition(
                    sale.saleId(),
                    SellSagaState.PREPARED,
                    SellSagaState.ESCROWED,
                    barrierProof(sale, SellSagaState.ESCROWED),
                    ""));

            SellStorageResult settled = SellPersistenceTestFixture.await(
                    fixture.sells().settleEscrowed(sale.saleId()));
            SellStorageResult replayedSettlement = SellPersistenceTestFixture.await(
                    fixture.sells().settleEscrowed(sale.saleId()));

            assertEquals(SellStorageStatus.APPLIED, settled.status());
            assertEquals(SellSagaState.COMPLETED, settled.saga().orElseThrow().state());
            assertEquals(2, settled.saga().orElseThrow().revision());
            assertEquals(SellStorageStatus.ALREADY_APPLIED, replayedSettlement.status());
            assertTrue(SellPersistenceTestFixture.await(
                    fixture.sells().activeSale(sale.playerId())).isEmpty());
            assertTrue(SellPersistenceTestFixture.await(
                    fixture.sells().recoverableSales(10)).isEmpty());

            var balance = SellPersistenceTestFixture.await(fixture.money().balance(sale.playerId()));
            assertEquals(MoneyBalanceStatus.AVAILABLE, balance.status());
            assertEquals(sale.total(), balance.balance().orElseThrow());

            List<CompletedSellReceipt> receipts = SellPersistenceTestFixture.await(
                    fixture.sells().receipts(sale.playerId(), 0L, 100));
            assertEquals(1, receipts.size());
            assertEquals(
                    receipts.getFirst().sequence(),
                    SellPersistenceTestFixture.await(
                            fixture.sells().recentReceipts(
                                    sale.playerId(), 0L, 100))
                            .getFirst().sequence());
            CompletedSellReceipt receipt = receipts.getFirst();
            assertEquals(sale.saleId(), receipt.saleId());
            assertEquals(sale.receiptId(), receipt.receiptId());
            assertEquals(sale.playerId(), receipt.playerId());
            assertEquals(sale.total(), receipt.total());
            assertEquals(CATALOGUE, receipt.priceCatalogFingerprint());
            assertEquals(
                    List.of(new CompletedSellReceipt.Line(
                            "minecraft:stone",
                            sale.totalQuantity(),
                            sale.total())),
                    receipt.lines());
            assertEquals(32, receipt.receiptSha256().length);
            byte[] exposedReceiptHash = receipt.receiptSha256();
            exposedReceiptHash[0] ^= 1;
            assertFalse(java.util.Arrays.equals(exposedReceiptHash, receipt.receiptSha256()));

            CompletedSellReceipt directReceipt = SellPersistenceTestFixture.await(
                    fixture.sells().receipt(sale.saleId())).orElseThrow();
            assertEquals(receipt.sequence(), directReceipt.sequence());
            assertArrayEquals(receipt.receiptSha256(), directReceipt.receiptSha256());

            List<CompletedSellOutboxEvent> outbox = SellPersistenceTestFixture.await(
                    fixture.sells().replayCompleted(0L, 100));
            assertEquals(1, outbox.size());
            CompletedSellOutboxEvent event = outbox.getFirst();
            assertEquals(sale.eventId(), event.eventId());
            assertEquals(receipt.sequence(), event.receipt().sequence());
            assertArrayEquals(receipt.receiptSha256(), event.receipt().receiptSha256());
            assertTrue(SellPersistenceTestFixture.await(
                    fixture.sells().replayCompleted(event.sequence(), 100)).isEmpty());

            assertEquals(1L, fixture.queryLong("SELECT COUNT(*) FROM money_transactions"));
            assertEquals(2L, fixture.queryLong("SELECT COUNT(*) FROM money_ledger_entries"));
            assertEquals(1L, fixture.queryLong("SELECT COUNT(*) FROM sell_receipts"));
            assertEquals(1L, fixture.queryLong("SELECT COUNT(*) FROM sell_outbox"));

            assertEquals(MoneyServiceState.READY, fixture.restart().state());
            assertEquals(1, SellPersistenceTestFixture.await(
                    fixture.sells().receipts(sale.playerId(), 0L, 100)).size());
            assertEquals(1, SellPersistenceTestFixture.await(
                    fixture.sells().replayCompleted(0L, 100)).size());
            assertEquals(
                    sale.total(),
                    SellPersistenceTestFixture.await(fixture.money().balance(sale.playerId()))
                            .balance()
                            .orElseThrow());
        }
    }

    @Test
    void receiptInsertGuardRejectsAReceiptBoundToTheWrongPostedMoneyOperation() throws Exception {
        try (SellPersistenceTestFixture fixture = SellPersistenceTestFixture.ready(temporaryDirectory)) {
            SellPreparedSale sale = sale(UUID.randomUUID(), UUID.randomUUID(), 26);
            SellPersistenceTestFixture.await(fixture.sells().prepare(sale));
            SellPersistenceTestFixture.await(fixture.sells().transition(
                    sale.saleId(),
                    SellSagaState.PREPARED,
                    SellSagaState.ESCROWED,
                    barrierProof(sale, SellSagaState.ESCROWED),
                    ""));
            assertEquals(
                    MoneyTransactionStatus.APPLIED,
                    SellPersistenceTestFixture.await(fixture.money().credit(
                            sale.saleId(),
                            sale.playerId(),
                            MoneySystemAccount.SELL_SOURCE,
                            sale.total(),
                            MoneyTransactionReason.SELL,
                            MoneyMetadata.empty())).status());
            UUID wrongOperation = UUID.randomUUID();
            assertEquals(
                    MoneyTransactionStatus.APPLIED,
                    SellPersistenceTestFixture.await(fixture.money().credit(
                            wrongOperation,
                            sale.playerId(),
                            MoneySystemAccount.SELL_SOURCE,
                            sale.total(),
                            MoneyTransactionReason.SELL,
                            MoneyMetadata.empty())).status());
            long completedAt = fixture.queryLong(
                    "SELECT decided_at_ms FROM money_transactions WHERE operation_id = "
                            + blob(uuidBytes(sale.saleId())));
            SellSagaSnapshot saga = SellPersistenceTestFixture.await(
                    fixture.sells().sale(sale.saleId())).orElseThrow();
            byte[] canonical = SellPayloadCodec.receiptCanonical(saga, completedAt);
            byte[] hash = SellPayloadCodec.sha256(canonical);

            assertThrows(
                    SQLException.class,
                    () -> fixture.executeSql(receiptInsertSql(
                            sale,
                            wrongOperation,
                            canonical,
                            hash,
                            completedAt)));

            assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM sell_receipts"));
            assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM sell_outbox"));
            assertEquals(MoneyServiceState.READY, fixture.money().state());
        }
    }

    @Test
    void outboxInsertGuardRequiresExactSagaEventAndReceiptPayload() throws Exception {
        try (SellPersistenceTestFixture fixture = SellPersistenceTestFixture.ready(temporaryDirectory)) {
            SellPreparedSale sale = sale(UUID.randomUUID(), UUID.randomUUID(), 27);
            SellPersistenceTestFixture.await(fixture.sells().prepare(sale));
            SellPersistenceTestFixture.await(fixture.sells().transition(
                    sale.saleId(),
                    SellSagaState.PREPARED,
                    SellSagaState.ESCROWED,
                    barrierProof(sale, SellSagaState.ESCROWED),
                    ""));
            assertEquals(
                    MoneyTransactionStatus.APPLIED,
                    SellPersistenceTestFixture.await(fixture.money().credit(
                            sale.saleId(),
                            sale.playerId(),
                            MoneySystemAccount.SELL_SOURCE,
                            sale.total(),
                            MoneyTransactionReason.SELL,
                            MoneyMetadata.empty())).status());
            long completedAt = fixture.queryLong(
                    "SELECT decided_at_ms FROM money_transactions WHERE operation_id = "
                            + blob(uuidBytes(sale.saleId())));
            SellSagaSnapshot saga = SellPersistenceTestFixture.await(
                    fixture.sells().sale(sale.saleId())).orElseThrow();
            byte[] canonical = SellPayloadCodec.receiptCanonical(saga, completedAt);
            byte[] hash = SellPayloadCodec.sha256(canonical);
            fixture.executeSql(receiptInsertSql(
                    sale,
                    sale.saleId(),
                    canonical,
                    hash,
                    completedAt));

            assertThrows(
                    SQLException.class,
                    () -> fixture.executeSql(outboxInsertSql(
                            sale,
                            UUID.randomUUID(),
                            canonical,
                            hash,
                            completedAt)));
            assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM sell_outbox"));

            fixture.executeSql(outboxInsertSql(
                    sale,
                    sale.eventId(),
                    canonical,
                    hash,
                    completedAt));
            assertEquals(1L, fixture.queryLong("SELECT COUNT(*) FROM sell_outbox"));
            assertEquals(MoneyServiceState.READY, fixture.money().state());
        }
    }

    @Test
    void outboxReplayRejectsTamperedDurableEnvelopeProof() throws Exception {
        try (SellPersistenceTestFixture fixture =
                     SellPersistenceTestFixture.ready(temporaryDirectory)) {
            SellPreparedSale sale =
                    sale(UUID.randomUUID(), UUID.randomUUID(), 28);
            SellPersistenceTestFixture.await(fixture.sells().prepare(sale));
            SellPersistenceTestFixture.await(fixture.sells().transition(
                    sale.saleId(),
                    SellSagaState.PREPARED,
                    SellSagaState.ESCROWED,
                    barrierProof(sale, SellSagaState.ESCROWED),
                    ""));
            assertEquals(
                    SellStorageStatus.APPLIED,
                    SellPersistenceTestFixture.await(
                            fixture.sells().settleEscrowed(sale.saleId()))
                            .status());

            fixture.executeSql(
                    "DROP TRIGGER sell_outbox_immutable_update");
            fixture.executeSql(
                    """
                    UPDATE sell_outbox
                    SET event_id = randomblob(16),
                        payload_canonical = zeroblob(length(payload_canonical)),
                        created_at_ms = created_at_ms + 1
                    """);

            assertThrows(
                    Exception.class,
                    () -> SellPersistenceTestFixture.await(
                            fixture.sells().replayCompleted(0L, 100)));
        }
    }

    @Test
    void receiptWriteFailureRollsBackMoneyOutboxAndSagaAtomically() throws Exception {
        try (SellPersistenceTestFixture fixture = SellPersistenceTestFixture.ready(temporaryDirectory)) {
            SellPreparedSale sale = sale(UUID.randomUUID(), UUID.randomUUID(), 7);
            SellPersistenceTestFixture.await(fixture.sells().prepare(sale));
            SellPersistenceTestFixture.await(fixture.sells().transition(
                    sale.saleId(),
                    SellSagaState.PREPARED,
                    SellSagaState.ESCROWED,
                    barrierProof(sale, SellSagaState.ESCROWED),
                    ""));
            fixture.executeSql(
                    """
                    CREATE TRIGGER test_abort_sell_receipt
                    BEFORE INSERT ON sell_receipts
                    BEGIN
                        SELECT RAISE(ABORT, 'injected receipt failure');
                    END
                    """);

            SellStorageResult failure = SellPersistenceTestFixture.await(
                    fixture.sells().settleEscrowed(sale.saleId()));

            assertEquals(SellStorageStatus.STORAGE_UNAVAILABLE, failure.status());
            assertEquals("SELL_STORAGE_FAILURE", failure.failureCode());
            assertEquals(MoneyServiceState.FAILED, fixture.money().state());
            assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM money_transactions"));
            assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM money_ledger_entries"));
            assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM sell_receipts"));
            assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM sell_outbox"));
            assertEquals(2L, fixture.queryLong("SELECT COUNT(*) FROM sell_saga_transitions"));
            assertEquals(
                    "ESCROWED",
                    fixture.queryString("SELECT state FROM sell_sagas"));
        }
    }

    @Test
    void conflictingPreexistingMoneyOperationPlacesEscrowOnManualHoldWithoutReceipt() throws Exception {
        try (SellPersistenceTestFixture fixture = SellPersistenceTestFixture.ready(temporaryDirectory)) {
            SellPreparedSale sale = sale(UUID.randomUUID(), UUID.randomUUID(), 6);
            SellPersistenceTestFixture.await(fixture.sells().prepare(sale));
            SellPersistenceTestFixture.await(fixture.sells().transition(
                    sale.saleId(),
                    SellSagaState.PREPARED,
                    SellSagaState.ESCROWED,
                    barrierProof(sale, SellSagaState.ESCROWED),
                    ""));
            UUID wrongPlayer = UUID.randomUUID();
            var seeded = SellPersistenceTestFixture.await(fixture.money().credit(
                    sale.saleId(),
                    wrongPlayer,
                    MoneySystemAccount.SELL_SOURCE,
                    sale.total(),
                    MoneyTransactionReason.SELL,
                    MoneyMetadata.empty()));
            assertEquals(MoneyTransactionStatus.APPLIED, seeded.status());

            SellStorageResult conflict = SellPersistenceTestFixture.await(
                    fixture.sells().settleEscrowed(sale.saleId()));

            assertEquals(SellStorageStatus.CONFLICTING_IDEMPOTENCY_KEY, conflict.status());
            assertEquals("MONEY_IDEMPOTENCY_CONFLICT", conflict.failureCode());
            assertEquals(SellSagaState.MANUAL_HOLD, conflict.saga().orElseThrow().state());
            assertEquals(
                    sale.saleId(),
                    SellPersistenceTestFixture.await(fixture.sells().activeSale(sale.playerId()))
                            .orElseThrow()
                            .saleId());
            assertEquals(
                    List.of(sale.saleId()),
                    SellPersistenceTestFixture.await(fixture.sells().recoverableSales(10))
                            .stream()
                            .map(SellSagaSnapshot::saleId)
                            .toList());
            SellPreparedSale second = sale(UUID.randomUUID(), sale.playerId(), 60);
            SellStorageResult blocked = SellPersistenceTestFixture.await(
                    fixture.sells().prepare(second));
            assertEquals(SellStorageStatus.ILLEGAL_STATE, blocked.status());
            assertEquals("PLAYER_ALREADY_HAS_ACTIVE_SELL", blocked.failureCode());
            assertEquals(sale.saleId(), blocked.saga().orElseThrow().saleId());
            assertTrue(SellPersistenceTestFixture.await(
                    fixture.sells().receipt(sale.saleId())).isEmpty());
            assertTrue(SellPersistenceTestFixture.await(
                    fixture.sells().replayCompleted(0L, 100)).isEmpty());
            assertEquals(
                    MoneyAmount.ZERO,
                    SellPersistenceTestFixture.await(fixture.money().balance(sale.playerId()))
                            .balance()
                            .orElseThrow());
            assertEquals(
                    sale.total(),
                    SellPersistenceTestFixture.await(fixture.money().balance(wrongPlayer))
                            .balance()
                            .orElseThrow());
            assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM sell_receipts"));
            assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM sell_outbox"));
            assertEquals(3L, fixture.queryLong("SELECT COUNT(*) FROM sell_saga_transitions"));
        }
    }

    @Test
    void publicQueryBoundsFailSynchronouslyInsteadOfStrandingFutures() throws Exception {
        try (SellPersistenceTestFixture fixture = SellPersistenceTestFixture.ready(temporaryDirectory)) {
            UUID playerId = UUID.randomUUID();

            assertThrows(
                    IllegalArgumentException.class,
                    () -> fixture.sells().receipts(playerId, -1L, 1));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> fixture.sells().receipts(playerId, 0L, 101));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> fixture.sells().recentReceipts(playerId, -1L, 1));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> fixture.sells().recentReceipts(playerId, 0L, 101));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> fixture.sells().replayCompleted(-1L, 1));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> fixture.sells().replayCompleted(0L, 101));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> fixture.sells().recoverableSales(0));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> fixture.sells().transition(
                            UUID.randomUUID(),
                            SellSagaState.PREPARED,
                            SellSagaState.ESCROWED,
                            new byte[31],
                            ""));
            assertThrows(
                    IllegalArgumentException.class,
                    () -> fixture.sells().transition(
                            UUID.randomUUID(),
                            SellSagaState.PREPARED,
                            SellSagaState.CANCELLED,
                            null,
                            "not_uppercase"));
            assertEquals(MoneyServiceState.READY, fixture.money().state());
        }
    }

    private byte[] barrierProof(SellPreparedSale sale, SellSagaState target) {
        return SellPayloadCodec.recoveryProof(
                sale.saleId(),
                sale.itemManifestSha256(),
                target.name());
    }

    private byte[] uuidBytes(UUID value) {
        return ByteBuffer.allocate(16)
                .putLong(value.getMostSignificantBits())
                .putLong(value.getLeastSignificantBits())
                .array();
    }

    private String blob(byte[] value) {
        return "X'" + HexFormat.of().formatHex(value) + "'";
    }

    private String receiptInsertSql(
            SellPreparedSale sale,
            UUID moneyOperationId,
            byte[] canonical,
            byte[] hash,
            long completedAt
    ) {
        return """
                INSERT INTO sell_receipts(
                    receipt_id, sale_id, money_operation_id, player_uuid, total_cents,
                    item_manifest_sha256, price_catalog_sha256, receipt_canonical,
                    receipt_sha256, completed_at_ms
                ) VALUES (
                    %s, %s, %s, %s, %d,
                    %s, '%s', %s, %s, %d
                )
                """.formatted(
                blob(uuidBytes(sale.receiptId())),
                blob(uuidBytes(sale.saleId())),
                blob(uuidBytes(moneyOperationId)),
                blob(uuidBytes(sale.playerId())),
                sale.total().cents(),
                blob(sale.itemManifestSha256()),
                sale.priceCatalogFingerprint(),
                blob(canonical),
                blob(hash),
                completedAt);
    }

    private String outboxInsertSql(
            SellPreparedSale sale,
            UUID eventId,
            byte[] canonical,
            byte[] hash,
            long completedAt
    ) {
        return """
                INSERT INTO sell_outbox(
                    event_id, sale_id, receipt_id, player_uuid, payload_version,
                    payload_canonical, payload_sha256, created_at_ms
                ) VALUES (
                    %s, %s, %s, %s, 1,
                    %s, %s, %d
                )
                """.formatted(
                blob(uuidBytes(eventId)),
                blob(uuidBytes(sale.saleId())),
                blob(uuidBytes(sale.receiptId())),
                blob(uuidBytes(sale.playerId())),
                blob(canonical),
                blob(hash),
                completedAt);
    }

    private SellPreparedSale sale(UUID saleId, UUID playerId, int seed) {
        byte[] itemBytes = {
                (byte) seed,
                (byte) (seed + 1),
                (byte) (seed + 2)
        };
        SellPreparedItem item = new SellPreparedItem(
                0,
                10,
                7,
                Material.STONE,
                2,
                itemBytes,
                SellPayloadCodec.sha256(itemBytes),
                MoneyAmount.ofCents(25),
                MoneyAmount.ofCents(50));
        return new SellPreparedSale(
                saleId,
                UUID.randomUUID(),
                UUID.randomUUID(),
                playerId,
                CATALOGUE,
                List.of(item));
    }

    private void assertPreparedSnapshot(SellPreparedSale expected, SellSagaSnapshot actual) {
        assertEquals(expected.saleId(), actual.saleId());
        assertEquals(expected.receiptId(), actual.receiptId());
        assertEquals(expected.eventId(), actual.eventId());
        assertEquals(expected.playerId(), actual.playerId());
        assertEquals(SellSagaState.PREPARED, actual.state());
        assertEquals(0, actual.revision());
        assertEquals(expected.priceCatalogFingerprint(), actual.priceCatalogFingerprint());
        assertArrayEquals(expected.requestSha256(), actual.requestSha256());
        assertArrayEquals(expected.itemManifestSha256(), actual.itemManifestSha256());
        assertEquals(expected.total(), actual.total());
        assertEquals(expected.items(), actual.items());
        assertEquals("", actual.failureCode());
    }
}
