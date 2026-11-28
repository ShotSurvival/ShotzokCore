package com.shotzok.economy.money.persistence;

import static com.shotzok.economy.money.persistence.MoneyTestFixture.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.MoneyMetadata;
import com.shotzok.economy.money.MoneyServiceState;
import com.shotzok.economy.money.MoneySystemAccount;
import com.shotzok.economy.money.MoneyTransactionReason;
import com.shotzok.economy.money.MoneyTransactionResult;
import com.shotzok.economy.money.MoneyTransactionStatus;
import com.shotzok.economy.money.config.MoneyConfig;
import com.shotzok.economy.money.config.MoneyIntegrityMode;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(30)
class SQLiteMoneyServiceShutdownTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void gracefulShutdownDrainsAcceptedWorkRejectsLaterWorkAndReleasesTheDatabase()
            throws Exception {
        UUID player = new UUID(0L, 600L);
        MoneyTestFixture first = MoneyTestFixture.ready(temporaryDirectory);
        try {
            first.start();
            List<CompletableFuture<MoneyTransactionResult>> accepted = new ArrayList<>();
            for (int index = 0; index < 128; index++) {
                accepted.add(first.service().credit(
                        new UUID(6L, index + 1L),
                        player,
                        MoneySystemAccount.SELL_SOURCE,
                        MoneyAmount.parse("0.01"),
                        MoneyTransactionReason.SELL,
                        MoneyMetadata.empty()));
            }

            var report = first.shutdown();
            assertFalse(report.timedOut());
            assertEquals(MoneyServiceState.CLOSED, report.finalState());
            assertEquals(128L, report.acceptedOperations());
            assertEquals(128L, report.completedOperations());
            for (CompletableFuture<MoneyTransactionResult> future : accepted) {
                assertEquals(MoneyTransactionStatus.APPLIED, await(future).status());
            }

            MoneyTransactionResult afterClose = await(first.service().credit(
                    new UUID(6L, 999L),
                    player,
                    MoneySystemAccount.SELL_SOURCE,
                    MoneyAmount.parse("1.00"),
                    MoneyTransactionReason.SELL,
                    MoneyMetadata.empty()));
            assertFalse(afterClose.applied());
            assertEquals("SHUTTING_DOWN", afterClose.failureCode());
            assertEquals(MoneyServiceState.CLOSED, first.shutdown().finalState());

            try (MoneyTestFixture reopened = MoneyTestFixture.ready(temporaryDirectory)) {
                assertEquals(MoneyServiceState.READY, reopened.start().state());
                assertEquals(
                        MoneyAmount.parse("1.28"),
                        await(reopened.service().balance(player)).balance().orElseThrow());
                assertTrue(await(reopened.service().reconciliationReport()).healthy());
            }
        } finally {
            first.close();
        }
    }

    @Test
    void shutdownBeforeStartIsImmediateAndIdempotent() throws Exception {
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory)) {
            var first = fixture.shutdown();
            var second = fixture.shutdown();

            assertEquals(MoneyServiceState.CLOSED, first.finalState());
            assertEquals(MoneyServiceState.CLOSED, second.finalState());
            assertFalse(first.timedOut());
            assertEquals(0L, first.acceptedOperations());
            assertEquals(0L, first.completedOperations());
            assertEquals(MoneyServiceState.CLOSED, fixture.start().state());
        }
    }

    @Test
    void timeoutInterruptsActiveWorkRejectsItsMutationAndReleasesStorage()
            throws Exception {
        MoneyConfig shortShutdown = new MoneyConfig(
                true,
                "Money",
                "$",
                MoneyAmount.ZERO,
                MoneyAmount.parse("100.00"),
                MoneyAmount.parse("10.00"),
                100,
                true,
                64,
                1_100,
                MoneyIntegrityMode.QUICK,
                true,
                true,
                2);
        InterruptibleBlockingInjector injector = new InterruptibleBlockingInjector();
        UUID player = new UUID(0L, 610L);
        MoneyTestFixture first = MoneyTestFixture.withConfig(
                temporaryDirectory,
                shortShutdown,
                injector);
        try {
            first.start();
            CompletableFuture<MoneyTransactionResult> operation = first.service().credit(
                    new UUID(6L, 610L),
                    player,
                    MoneySystemAccount.SELL_SOURCE,
                    MoneyAmount.parse("1.00"),
                    MoneyTransactionReason.SELL,
                    MoneyMetadata.empty());
            assertTrue(injector.awaitEntered());

            var report = first.shutdown();
            assertTrue(report.timedOut());
            assertEquals(MoneyServiceState.FAILED, report.finalState());
            assertEquals(MoneyTransactionStatus.STORAGE_UNAVAILABLE, await(operation).status());
            assertEquals(1L, report.acceptedOperations());
            assertEquals(1L, report.completedOperations());

            try (MoneyTestFixture reopened =
                         MoneyTestFixture.withConfig(temporaryDirectory, shortShutdown)) {
                assertEquals(MoneyServiceState.READY, reopened.start().state());
                assertEquals(
                        MoneyAmount.ZERO,
                        await(reopened.service().balance(player)).balance().orElseThrow());
                assertEquals(0L, reopened.queryLong("SELECT COUNT(*) FROM money_transactions"));
            }
        } finally {
            injector.release();
            first.close();
        }
    }

    @Test
    void forcedShutdownIsBoundedAndCancelsACommitBlockedInsideTheCommitGate()
            throws Exception {
        MoneyConfig shortShutdown = new MoneyConfig(
                true,
                "Money",
                "$",
                MoneyAmount.ZERO,
                MoneyAmount.parse("100.00"),
                MoneyAmount.parse("10.00"),
                100,
                true,
                64,
                1_100,
                MoneyIntegrityMode.QUICK,
                true,
                true,
                2);
        UninterruptibleCommitInjector injector = new UninterruptibleCommitInjector();
        Path root = temporaryDirectory.resolve("uninterruptible commit gate");
        UUID player = new UUID(0L, 611L);
        MoneyTestFixture first = MoneyTestFixture.withConfig(root, shortShutdown, injector);
        try {
            first.start();
            CompletableFuture<MoneyTransactionResult> operation = first.service().credit(
                    new UUID(6L, 611L),
                    player,
                    MoneySystemAccount.SELL_SOURCE,
                    MoneyAmount.parse("1.00"),
                    MoneyTransactionReason.SELL,
                    MoneyMetadata.empty());
            assertTrue(injector.entered.await(5, TimeUnit.SECONDS));

            long started = System.nanoTime();
            var report = first.shutdown();
            long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            assertTrue(report.timedOut());
            assertEquals(MoneyServiceState.FAILED, report.finalState());
            assertEquals("SHUTDOWN_COMMIT_OUTCOME_UNKNOWN", report.failureCode());
            assertTrue(elapsedMillis < 6_000L, () -> "shutdown took " + elapsedMillis + "ms");

            injector.release.countDown();
            assertEquals(MoneyTransactionStatus.SERVICE_CLOSING, await(operation).status());
            first.shutdown();

            try (MoneyTestFixture reopened = MoneyTestFixture.withConfig(root, shortShutdown)) {
                assertEquals(MoneyServiceState.READY, reopened.start().state());
                assertEquals(
                        MoneyAmount.ZERO,
                        await(reopened.service().balance(player)).balance().orElseThrow());
                assertEquals(0L, reopened.queryLong("SELECT COUNT(*) FROM money_transactions"));
            }
        } finally {
            injector.release.countDown();
            first.close();
        }
    }

    private static final class InterruptibleBlockingInjector implements MoneyStoreFaultInjector {
        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);

        @Override
        public void at(FaultPoint point) throws SQLException {
            if (point != FaultPoint.AFTER_TRANSACTION_HEADER) {
                return;
            }
            entered.countDown();
            try {
                if (!release.await(20, TimeUnit.SECONDS)) {
                    throw new SQLException("Timed out waiting in shutdown fault injector.");
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new SQLException("Shutdown fault injector was interrupted.", exception);
            }
        }

        private boolean awaitEntered() throws InterruptedException {
            return entered.await(5, TimeUnit.SECONDS);
        }

        private void release() {
            release.countDown();
        }
    }

    private static final class UninterruptibleCommitInjector implements MoneyStoreFaultInjector {
        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);

        @Override
        public void at(FaultPoint point) {
            if (point != FaultPoint.INSIDE_COMMIT_GATE_BEFORE_SQLITE_COMMIT) {
                return;
            }
            entered.countDown();
            while (release.getCount() > 0L) {
                try {
                    release.await(100, TimeUnit.MILLISECONDS);
                } catch (InterruptedException ignored) {
                    Thread.interrupted();
                }
            }
        }
    }
}
