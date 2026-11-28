package com.shotzok.economy.money.persistence;

import static com.shotzok.economy.money.persistence.MoneyTestFixture.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.MoneyServiceState;
import com.shotzok.economy.money.MoneyShutdownReport;
import com.shotzok.economy.money.config.MoneyConfig;
import com.shotzok.economy.money.routing.MoneyRoutingReport;
import com.shotzok.economy.money.routing.MoneyRoutingStatus;
import com.shotzok.economy.sell.CompletedSellReceipt;
import com.shotzok.economy.sell.SellPayloadCodec;
import com.shotzok.economy.sell.SellPreparedItem;
import com.shotzok.economy.sell.SellPreparedSale;
import com.shotzok.economy.sell.SellSagaState;
import com.shotzok.economy.sell.SellStorageResult;
import com.shotzok.economy.sell.SellStorageStatus;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bukkit.Material;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(30)
class SQLiteMoneySellFaultIntegrationTest {
    private static final String CATALOGUE = "e".repeat(64);
    private static final List<MoneyStoreFaultInjector.FaultPoint> PRE_COMMIT_POINTS =
            List.of(
                    MoneyStoreFaultInjector.FaultPoint.BEFORE_SELL_MONEY_POSTING,
                    MoneyStoreFaultInjector.FaultPoint.AFTER_SELL_MONEY_POSTING,
                    MoneyStoreFaultInjector.FaultPoint.BEFORE_SELL_RECEIPT,
                    MoneyStoreFaultInjector.FaultPoint.AFTER_SELL_RECEIPT,
                    MoneyStoreFaultInjector.FaultPoint.BEFORE_COMMIT);

    @TempDir
    Path temporaryDirectory;

    @BeforeAll
    static void installPaperRegistry() throws Exception {
        Class<?> bootstrap = Class.forName(
                "com.shotzok.economy.sell.PaperRegistryTestBootstrap");
        Method install = bootstrap.getDeclaredMethod("install");
        install.setAccessible(true);
        install.invoke(null);
    }

    @TestFactory
    List<DynamicTest> everySellPreCommitFaultRollsBackAllSettlementEffects() {
        return PRE_COMMIT_POINTS.stream()
                .map(point -> dynamicTest(point.name(), () ->
                        assertPreCommitRollbackAndRetry(point)))
                .toList();
    }

    @Test
    void durableCommitAcknowledgementLossConvergesByTheSameSaleId() throws Exception {
        ArmableFailOnceInjector injector = new ArmableFailOnceInjector(
                MoneyStoreFaultInjector.FaultPoint
                        .AFTER_DURABLE_COMMIT_BEFORE_ACKNOWLEDGEMENT);
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(
                temporaryDirectory.resolve("durable acknowledgement loss"),
                injector)) {
            assertEquals(MoneyServiceState.READY, fixture.start().state());
            SellPreparedSale sale = sale(60);
            prepareEscrowed(fixture, sale);
            injector.arm();

            SellStorageResult unknown = await(
                    fixture.service().settleEscrowed(sale.saleId()));

            assertEquals(SellStorageStatus.COMMIT_OUTCOME_UNKNOWN, unknown.status());
            assertEquals("COMMIT_OUTCOME_UNKNOWN", unknown.failureCode());
            assertEquals(MoneyServiceState.FAILED, fixture.service().state());
            assertDurableCompletionRows(fixture);

            assertEquals(MoneyServiceState.READY, fixture.restart().state());
            SellStorageResult retry = await(
                    fixture.service().settleEscrowed(sale.saleId()));

            assertEquals(SellStorageStatus.ALREADY_APPLIED, retry.status());
            assertEquals(SellSagaState.COMPLETED, retry.saga().orElseThrow().state());
            assertCompletedExactlyOnce(fixture, sale);
        }
    }

    @Test
    void concurrentSettlementOfTheSameSaleCreditsAndCompletesExactlyOnce()
            throws Exception {
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(
                temporaryDirectory.resolve("concurrent same sale"))) {
            assertEquals(MoneyServiceState.READY, fixture.start().state());
            SellPreparedSale sale = sale(70);
            prepareEscrowed(fixture, sale);

            CompletableFuture<SellStorageResult> first =
                    fixture.service().settleEscrowed(sale.saleId());
            CompletableFuture<SellStorageResult> second =
                    fixture.service().settleEscrowed(sale.saleId());
            SellStorageResult firstResult = await(first);
            SellStorageResult secondResult = await(second);

            assertEquals(
                    Set.of(SellStorageStatus.APPLIED, SellStorageStatus.ALREADY_APPLIED),
                    Set.of(firstResult.status(), secondResult.status()));
            assertEquals(SellSagaState.COMPLETED, firstResult.saga().orElseThrow().state());
            assertEquals(SellSagaState.COMPLETED, secondResult.saga().orElseThrow().state());
            assertCompletedExactlyOnce(fixture, sale);
        }
    }

    @Test
    void routingPermitInvalidationRollsBackAnInFlightSellBeforeCommit()
            throws Exception {
        ArmableBlockingInjector injector = new ArmableBlockingInjector(
                MoneyStoreFaultInjector.FaultPoint.AFTER_SELL_MONEY_POSTING);
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(
                temporaryDirectory.resolve("sell routing permit"),
                injector)) {
            assertEquals(MoneyServiceState.READY, fixture.start().state());
            SellPreparedSale sale = sale(80);
            prepareEscrowed(fixture, sale);
            injector.arm();

            CompletableFuture<SellStorageResult> inFlight =
                    fixture.service().settleEscrowed(sale.saleId());
            assertTrue(
                    injector.awaitEntered(),
                    "Sell settlement did not reach the controlled fault boundary.");
            fixture.gate().update(new MoneyRoutingReport(
                    MoneyRoutingStatus.CONFLICT,
                    MoneyTestFixture.NOW.plusSeconds(1L),
                    List.of("external Money authority appeared"),
                    List.of("remove the conflicting authority")));
            fixture.service().routingChanged();
            injector.release();

            SellStorageResult conflict = await(inFlight);
            assertEquals(SellStorageStatus.ROUTING_CONFLICT, conflict.status());
            assertEquals("ROUTING_CONFLICT", conflict.failureCode());
            assertEquals(MoneyServiceState.ROUTING_CONFLICT, fixture.service().state());
            assertSettlementRolledBack(fixture);
        } finally {
            injector.release();
        }
    }

    @Test
    void preparePreCommitFailureLeavesNoSagaAndSameIdRetriesCleanly()
            throws Exception {
        ArmableFailOnceInjector injector = new ArmableFailOnceInjector(
                MoneyStoreFaultInjector.FaultPoint.BEFORE_COMMIT);
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(
                temporaryDirectory.resolve("prepare precommit failure"),
                injector)) {
            assertEquals(MoneyServiceState.READY, fixture.start().state());
            SellPreparedSale sale = sale(90);
            injector.arm();

            SellStorageResult failed = await(fixture.service().prepare(sale));

            assertEquals(SellStorageStatus.STORAGE_UNAVAILABLE, failed.status());
            assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM sell_sagas"));
            assertEquals(0L, fixture.queryLong(
                    "SELECT COUNT(*) FROM sell_escrow_items"));
            assertEquals(0L, fixture.queryLong(
                    "SELECT COUNT(*) FROM sell_saga_transitions"));
            assertEquals(MoneyServiceState.READY, fixture.restart().state());
            assertEquals(
                    SellStorageStatus.APPLIED,
                    await(fixture.service().prepare(sale)).status());
        }
    }

    @Test
    void prepareAcknowledgementLossReplaysOneDurablePreparedSaga()
            throws Exception {
        ArmableFailOnceInjector injector = new ArmableFailOnceInjector(
                MoneyStoreFaultInjector.FaultPoint
                        .AFTER_DURABLE_COMMIT_BEFORE_ACKNOWLEDGEMENT);
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(
                temporaryDirectory.resolve("prepare acknowledgement loss"),
                injector)) {
            assertEquals(MoneyServiceState.READY, fixture.start().state());
            SellPreparedSale sale = sale(91);
            injector.arm();

            SellStorageResult unknown = await(fixture.service().prepare(sale));

            assertEquals(SellStorageStatus.COMMIT_OUTCOME_UNKNOWN, unknown.status());
            assertEquals(1L, fixture.queryLong("SELECT COUNT(*) FROM sell_sagas"));
            assertEquals(1L, fixture.queryLong(
                    "SELECT COUNT(*) FROM sell_escrow_items"));
            assertEquals(1L, fixture.queryLong(
                    "SELECT COUNT(*) FROM sell_saga_transitions"));
            assertEquals(MoneyServiceState.READY, fixture.restart().state());
            SellStorageResult replay = await(fixture.service().prepare(sale));
            assertEquals(SellStorageStatus.ALREADY_APPLIED, replay.status());
            assertEquals(SellSagaState.PREPARED, replay.saga().orElseThrow().state());
            assertEquals(1L, fixture.queryLong("SELECT COUNT(*) FROM sell_sagas"));
        }
    }

    @Test
    void routingConflictAfterCommitReportsConflictButReplaysOneCompletion()
            throws Exception {
        ArmableBlockingInjector injector = new ArmableBlockingInjector(
                MoneyStoreFaultInjector.FaultPoint.AFTER_COMMIT);
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(
                temporaryDirectory.resolve("sell postcommit routing"),
                injector)) {
            assertEquals(MoneyServiceState.READY, fixture.start().state());
            SellPreparedSale sale = sale(92);
            prepareEscrowed(fixture, sale);
            injector.arm();

            CompletableFuture<SellStorageResult> inFlight =
                    fixture.service().settleEscrowed(sale.saleId());
            assertTrue(injector.awaitEntered());
            fixture.gate().update(new MoneyRoutingReport(
                    MoneyRoutingStatus.CONFLICT,
                    MoneyTestFixture.NOW.plusSeconds(2L),
                    List.of("late external authority"),
                    List.of("remove late authority")));
            fixture.service().routingChanged();
            injector.release();

            SellStorageResult conflict = await(inFlight);
            assertEquals(SellStorageStatus.ROUTING_CONFLICT, conflict.status());
            assertEquals("ROUTING_CONFLICT_AFTER_COMMIT", conflict.failureCode());
            assertDurableCompletionRows(fixture);
            assertEquals(
                    sale.total().cents(),
                    fixture.queryLong(
                            "SELECT projection.balance_cents "
                                    + "FROM money_accounts account "
                                    + "JOIN money_balance_projection projection "
                                    + "ON projection.account_id = account.account_id "
                                    + "WHERE account.kind = 'PLAYER'"));
        } finally {
            injector.release();
        }
    }

    @Test
    void saturatedSellQueueRejectsExcessWithoutCreatingItsSaga()
            throws Exception {
        ArmableBlockingInjector injector = new ArmableBlockingInjector(
                MoneyStoreFaultInjector.FaultPoint.BEFORE_COMMIT);
        MoneyConfig config = withQueueCapacity(
                MoneyTestFixture.defaultConfig(),
                64);
        try (MoneyTestFixture fixture = MoneyTestFixture.withConfig(
                temporaryDirectory.resolve("sell queue saturation"),
                config,
                injector)) {
            assertEquals(MoneyServiceState.READY, fixture.start().state());
            SellPreparedSale blocker = sale(100);
            prepareEscrowed(fixture, blocker);
            injector.arm();
            CompletableFuture<SellStorageResult> blocked =
                    fixture.service().settleEscrowed(blocker.saleId());
            assertTrue(injector.awaitEntered());

            List<CompletableFuture<SellStorageResult>> queued =
                    new ArrayList<>();
            for (int seed = 101; seed < 165; seed++) {
                queued.add(fixture.service().prepare(sale(seed)));
            }
            SellPreparedSale rejectedSale = sale(165);
            SellStorageResult rejected = await(
                    fixture.service().prepare(rejectedSale));

            assertEquals(SellStorageStatus.STORAGE_UNAVAILABLE, rejected.status());
            assertEquals("OVERLOADED", rejected.failureCode());
            assertEquals(1L, fixture.queryLong(
                    "SELECT COUNT(*) FROM sell_sagas"));

            injector.release();
            assertEquals(SellStorageStatus.APPLIED, await(blocked).status());
            for (CompletableFuture<SellStorageResult> future : queued) {
                assertEquals(SellStorageStatus.APPLIED, await(future).status());
            }
        } finally {
            injector.release();
        }
    }

    @Test
    void gracefulShutdownDrainsAcceptedSellAndRejectsNewSellWork()
            throws Exception {
        ArmableBlockingInjector injector = new ArmableBlockingInjector(
                MoneyStoreFaultInjector.FaultPoint
                        .INSIDE_COMMIT_GATE_BEFORE_SQLITE_COMMIT);
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(
                temporaryDirectory.resolve("sell graceful shutdown"),
                injector)) {
            assertEquals(MoneyServiceState.READY, fixture.start().state());
            SellPreparedSale sale = sale(170);
            prepareEscrowed(fixture, sale);
            injector.arm();
            CompletableFuture<SellStorageResult> accepted =
                    fixture.service().settleEscrowed(sale.saleId());
            assertTrue(injector.awaitEntered());

            CompletableFuture<MoneyShutdownReport> shutdown =
                    CompletableFuture.supplyAsync(fixture.service()::shutdown);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2L);
            while (fixture.service().state() != MoneyServiceState.CLOSING
                    && System.nanoTime() < deadline) {
                Thread.onSpinWait();
            }
            assertEquals(MoneyServiceState.CLOSING, fixture.service().state());
            SellStorageResult rejected = await(
                    fixture.service().prepare(sale(171)));
            assertEquals(SellStorageStatus.SERVICE_CLOSING, rejected.status());

            injector.release();
            assertEquals(SellStorageStatus.APPLIED, await(accepted).status());
            MoneyShutdownReport report = await(shutdown);
            assertEquals(MoneyServiceState.CLOSED, report.finalState());
            assertTrue(!report.timedOut());
            assertDurableCompletionRows(fixture);

            assertEquals(MoneyServiceState.READY, fixture.restart().state());
            assertEquals(
                    SellStorageStatus.ALREADY_APPLIED,
                    await(fixture.service().settleEscrowed(sale.saleId())).status());
            assertCompletedExactlyOnce(fixture, sale);
        } finally {
            injector.release();
        }
    }

    private void assertPreCommitRollbackAndRetry(
            MoneyStoreFaultInjector.FaultPoint point
    ) throws Exception {
        ArmableFailOnceInjector injector = new ArmableFailOnceInjector(point);
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(
                temporaryDirectory.resolve("sell fault " + point.name()),
                injector)) {
            assertEquals(MoneyServiceState.READY, fixture.start().state());
            SellPreparedSale sale = sale(point.ordinal());
            prepareEscrowed(fixture, sale);
            injector.arm();

            SellStorageResult failure = await(
                    fixture.service().settleEscrowed(sale.saleId()));

            assertEquals(
                    SellStorageStatus.STORAGE_UNAVAILABLE,
                    failure.status(),
                    () -> "Unexpected status at " + point);
            assertEquals(
                    "SELL_STORAGE_FAILURE",
                    failure.failureCode(),
                    () -> "Unexpected failure code at " + point);
            assertEquals(
                    MoneyServiceState.FAILED,
                    fixture.service().state(),
                    () -> "Injected SQL faults must fail closed at " + point);
            assertSettlementRolledBack(fixture);
            assertEquals(
                    MoneyServiceState.READY,
                    fixture.restart().state(),
                    () -> "Clean restart did not recover after " + point);

            SellStorageResult applied = await(
                    fixture.service().settleEscrowed(sale.saleId()));
            SellStorageResult replay = await(
                    fixture.service().settleEscrowed(sale.saleId()));

            assertEquals(SellStorageStatus.APPLIED, applied.status());
            assertEquals(SellStorageStatus.ALREADY_APPLIED, replay.status());
            assertCompletedExactlyOnce(fixture, sale);
        }
    }

    private void prepareEscrowed(
            MoneyTestFixture fixture,
            SellPreparedSale sale
    ) throws Exception {
        assertEquals(MoneySchema.LATEST_VERSION, fixture.queryLong("PRAGMA user_version"));
        SellStorageResult prepared = await(fixture.service().prepare(sale));
        SellStorageResult escrowed = await(fixture.service().transition(
                sale.saleId(),
                SellSagaState.PREPARED,
                SellSagaState.ESCROWED,
                SellPayloadCodec.recoveryProof(
                        sale.saleId(),
                        sale.itemManifestSha256(),
                        "ESCROWED"),
                ""));
        assertEquals(SellStorageStatus.APPLIED, prepared.status());
        assertEquals(SellStorageStatus.APPLIED, escrowed.status());
        assertEquals(SellSagaState.ESCROWED, escrowed.saga().orElseThrow().state());
    }

    private void assertSettlementRolledBack(MoneyTestFixture fixture)
            throws Exception {
        assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM money_transactions"));
        assertEquals(0L, fixture.queryLong(
                "SELECT COUNT(*) FROM money_transaction_requests"));
        assertEquals(0L, fixture.queryLong(
                "SELECT COUNT(*) FROM money_transaction_metadata"));
        assertEquals(0L, fixture.queryLong(
                "SELECT COUNT(*) FROM money_transaction_attempts"));
        assertEquals(0L, fixture.queryLong(
                "SELECT COUNT(*) FROM money_ledger_entries"));
        assertEquals(0L, fixture.queryLong(
                "SELECT COUNT(*) FROM money_accounts WHERE kind = 'PLAYER'"));
        assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM sell_receipts"));
        assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM sell_outbox"));
        assertEquals(1L, fixture.queryLong("SELECT COUNT(*) FROM sell_sagas"));
        assertEquals(1L, fixture.queryLong("SELECT COUNT(*) FROM sell_escrow_items"));
        assertEquals(2L, fixture.queryLong("SELECT COUNT(*) FROM sell_saga_transitions"));
        assertEquals(1L, fixture.queryLong("SELECT revision FROM sell_sagas"));
        assertEquals("ESCROWED", fixture.queryString("SELECT state FROM sell_sagas"));
    }

    private void assertDurableCompletionRows(MoneyTestFixture fixture)
            throws Exception {
        assertEquals(1L, fixture.queryLong("SELECT COUNT(*) FROM money_transactions"));
        assertEquals(2L, fixture.queryLong(
                "SELECT COUNT(*) FROM money_transaction_requests"));
        assertEquals(1L, fixture.queryLong(
                "SELECT COUNT(*) FROM money_transaction_attempts"));
        assertEquals(2L, fixture.queryLong(
                "SELECT COUNT(*) FROM money_ledger_entries"));
        assertEquals(1L, fixture.queryLong(
                "SELECT COUNT(*) FROM money_accounts WHERE kind = 'PLAYER'"));
        assertEquals(1L, fixture.queryLong("SELECT COUNT(*) FROM sell_receipts"));
        assertEquals(1L, fixture.queryLong("SELECT COUNT(*) FROM sell_outbox"));
        assertEquals(1L, fixture.queryLong("SELECT COUNT(*) FROM sell_sagas"));
        assertEquals(3L, fixture.queryLong("SELECT COUNT(*) FROM sell_saga_transitions"));
        assertEquals(2L, fixture.queryLong("SELECT revision FROM sell_sagas"));
        assertEquals("COMPLETED", fixture.queryString("SELECT state FROM sell_sagas"));
    }

    private void assertCompletedExactlyOnce(
            MoneyTestFixture fixture,
            SellPreparedSale sale
    ) throws Exception {
        assertDurableCompletionRows(fixture);
        assertEquals(
                sale.total(),
                await(fixture.service().balance(sale.playerId()))
                        .balance()
                        .orElseThrow());
        CompletedSellReceipt receipt = await(
                fixture.service().receipt(sale.saleId())).orElseThrow();
        assertEquals(sale.saleId(), receipt.saleId());
        assertEquals(sale.receiptId(), receipt.receiptId());
        assertEquals(
                List.of(sale.eventId()),
                await(fixture.service().replayCompleted(0L, 100))
                        .stream()
                        .map(event -> event.eventId())
                        .toList());
    }

    private SellPreparedSale sale(int seed) {
        byte[] itemBytes = ByteBuffer.allocate(16)
                .putLong(seed)
                .putLong(seed * 17L)
                .array();
        MoneyAmount unitPrice = MoneyAmount.ofCents(275L);
        int quantity = 2;
        SellPreparedItem item = new SellPreparedItem(
                0,
                0,
                Math.floorMod(seed, 36),
                Material.STONE,
                quantity,
                itemBytes,
                SellPayloadCodec.sha256(itemBytes),
                unitPrice,
                MoneyAmount.ofCents(unitPrice.cents() * quantity));
        return new SellPreparedSale(
                new UUID(100L, seed),
                new UUID(200L, seed),
                new UUID(300L, seed),
                new UUID(400L, seed),
                CATALOGUE,
                List.of(item));
    }

    private static MoneyConfig withQueueCapacity(
            MoneyConfig original,
            int queueCapacity
    ) {
        return new MoneyConfig(
                original.enabled(),
                original.displayName(),
                original.symbol(),
                original.startBalance(),
                original.maximumBalance(),
                original.maximumTransaction(),
                original.busyTimeoutMillis(),
                original.requireWal(),
                queueCapacity,
                original.shutdownTimeoutMillis(),
                original.integrityMode(),
                original.backupBeforeDestructiveMigrations(),
                original.failIfBackupCannotBeVerified(),
                original.backupRetentionCount());
    }

    private static final class ArmableFailOnceInjector
            implements MoneyStoreFaultInjector {
        private final FaultPoint target;
        private final AtomicBoolean armed = new AtomicBoolean();
        private final AtomicBoolean failed = new AtomicBoolean();

        private ArmableFailOnceInjector(FaultPoint target) {
            this.target = target;
        }

        void arm() {
            armed.set(true);
        }

        @Override
        public void at(FaultPoint point) throws SQLException {
            if (point == target
                    && armed.get()
                    && failed.compareAndSet(false, true)) {
                throw new SQLException("Injected sell fault at " + point);
            }
        }
    }

    private static final class ArmableBlockingInjector
            implements MoneyStoreFaultInjector {
        private final FaultPoint target;
        private final AtomicBoolean armed = new AtomicBoolean();
        private final AtomicBoolean blocked = new AtomicBoolean();
        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);

        private ArmableBlockingInjector(FaultPoint target) {
            this.target = target;
        }

        void arm() {
            armed.set(true);
        }

        boolean awaitEntered() throws InterruptedException {
            return entered.await(5L, TimeUnit.SECONDS);
        }

        void release() {
            release.countDown();
        }

        @Override
        public void at(FaultPoint point) throws SQLException {
            if (point != target
                    || !armed.get()
                    || !blocked.compareAndSet(false, true)) {
                return;
            }
            entered.countDown();
            try {
                if (!release.await(5L, TimeUnit.SECONDS)) {
                    throw new SQLException(
                            "Timed out waiting to release sell settlement.");
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new SQLException(
                        "Sell settlement fault boundary was interrupted.",
                        exception);
            }
        }
    }
}
