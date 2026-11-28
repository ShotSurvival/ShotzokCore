package com.shotzok.economy.money.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.MoneyMetadata;
import com.shotzok.economy.money.MoneySystemAccount;
import com.shotzok.economy.money.MoneyTransactionReason;
import com.shotzok.economy.money.MoneyTransactionStatus;
import com.shotzok.economy.money.routing.MoneyRoutingReport;
import com.shotzok.economy.money.routing.MoneyRoutingStatus;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(20)
class SQLiteMoneyServiceCompletionTest {
    @TempDir
    java.nio.file.Path temporaryDirectory;

    @Test
    void synchronousCompletionCallbackCanSubmitAndJoinAnotherDatabaseOperation()
            throws Exception {
        BlockingHeaderInjector blocker = new BlockingHeaderInjector();
        UUID player = new UUID(0L, 900L);
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(
                temporaryDirectory.resolve("nested completion"),
                blocker)) {
            fixture.start();
            CompletableFuture<MoneyAmount> nested = fixture.service().credit(
                            new UUID(9L, 1L),
                            player,
                            MoneySystemAccount.SELL_SOURCE,
                            MoneyAmount.parse("2.00"),
                            MoneyTransactionReason.SELL,
                            MoneyMetadata.empty())
                    .thenApply(result -> {
                        assertEquals(MoneyTransactionStatus.APPLIED, result.status());
                        return fixture.service().balance(player)
                                .join()
                                .balance()
                                .orElseThrow();
                    });

            assertTrue(blocker.entered.await(5, TimeUnit.SECONDS));
            blocker.release.countDown();
            assertEquals(MoneyAmount.parse("2.00"), nested.get(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void blockingCompletionCallbackCannotHoldTheRoutingAuthorityGate()
            throws Exception {
        BlockingHeaderInjector blocker = new BlockingHeaderInjector();
        CountDownLatch callbackEntered = new CountDownLatch(1);
        CountDownLatch callbackRelease = new CountDownLatch(1);
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(
                temporaryDirectory.resolve("routing gate callback"),
                blocker)) {
            fixture.start();
            CompletableFuture<?> callback = fixture.service().credit(
                            new UUID(9L, 2L),
                            new UUID(0L, 901L),
                            MoneySystemAccount.SELL_SOURCE,
                            MoneyAmount.parse("1.00"),
                            MoneyTransactionReason.SELL,
                            MoneyMetadata.empty())
                    .thenRun(() -> {
                        callbackEntered.countDown();
                        try {
                            callbackRelease.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException exception) {
                            Thread.currentThread().interrupt();
                        }
                    });

            assertTrue(blocker.entered.await(5, TimeUnit.SECONDS));
            blocker.release.countDown();
            assertTrue(callbackEntered.await(5, TimeUnit.SECONDS));

            CompletableFuture<Void> conflictUpdate = CompletableFuture.runAsync(() ->
                    fixture.gate().update(new MoneyRoutingReport(
                            MoneyRoutingStatus.CONFLICT,
                            MoneyTestFixture.NOW,
                            List.of("external /money appeared"),
                            List.of("restart after removing it"))));
            conflictUpdate.get(2, TimeUnit.SECONDS);

            callbackRelease.countDown();
            callback.get(5, TimeUnit.SECONDS);
        } finally {
            callbackRelease.countDown();
        }
    }

    private static final class BlockingHeaderInjector implements MoneyStoreFaultInjector {
        private final AtomicBoolean blocked = new AtomicBoolean();
        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);

        @Override
        public void at(FaultPoint point) throws SQLException {
            if (point != FaultPoint.AFTER_TRANSACTION_HEADER
                    || !blocked.compareAndSet(false, true)) {
                return;
            }
            entered.countDown();
            try {
                if (!release.await(5, TimeUnit.SECONDS)) {
                    throw new SQLException("Timed out waiting to release completion test operation.");
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new SQLException("Completion test operation was interrupted.", exception);
            }
        }
    }
}
