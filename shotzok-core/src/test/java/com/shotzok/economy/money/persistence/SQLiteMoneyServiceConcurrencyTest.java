package com.shotzok.economy.money.persistence;

import static com.shotzok.economy.money.persistence.MoneyTestFixture.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.MoneyMetadata;
import com.shotzok.economy.money.MoneySystemAccount;
import com.shotzok.economy.money.MoneyTransactionReason;
import com.shotzok.economy.money.MoneyTransactionResult;
import com.shotzok.economy.money.MoneyTransactionStatus;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.IntFunction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(45)
class SQLiteMoneyServiceConcurrencyTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void concurrentExactRetriesCommitOneImmutableOperation() throws Exception {
        UUID player = new UUID(0L, 700L);
        UUID operationId = new UUID(7L, 700L);
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory)) {
            fixture.start();

            List<MoneyTransactionResult> results = race(32, ignored ->
                    fixture.service().credit(
                            operationId,
                            player,
                            MoneySystemAccount.SELL_SOURCE,
                            MoneyAmount.parse("10.00"),
                            MoneyTransactionReason.SELL,
                            MoneyMetadata.empty()));

            assertEquals(1L, statusCount(results, MoneyTransactionStatus.APPLIED));
            assertEquals(31L, statusCount(results, MoneyTransactionStatus.ALREADY_APPLIED));
            assertEquals(1L, results.stream().map(MoneyTransactionResult::completedAt).distinct().count());
            assertEquals(MoneyAmount.parse("10.00"), await(fixture.service().balance(player)).balance().orElseThrow());
            assertEquals(1L, fixture.queryLong("SELECT COUNT(*) FROM money_transactions"));
            assertEquals(2L, fixture.queryLong("SELECT COUNT(*) FROM money_ledger_entries"));
            assertEquals(32L, fixture.queryLong("SELECT COUNT(*) FROM money_transaction_attempts"));
        }
    }

    @Test
    void concurrentConflictingPayloadsChooseOneAndNeverCombineAmounts() throws Exception {
        UUID player = new UUID(0L, 710L);
        UUID operationId = new UUID(7L, 710L);
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory)) {
            fixture.start();

            List<MoneyTransactionResult> results = race(32, index ->
                    fixture.service().credit(
                            operationId,
                            player,
                            MoneySystemAccount.SELL_SOURCE,
                            MoneyAmount.ofCents(index % 2 == 0 ? 100L : 200L),
                            MoneyTransactionReason.SELL,
                            MoneyMetadata.empty()));

            assertEquals(1L, statusCount(results, MoneyTransactionStatus.APPLIED));
            assertEquals(15L, statusCount(results, MoneyTransactionStatus.ALREADY_APPLIED));
            assertEquals(16L, statusCount(
                    results,
                    MoneyTransactionStatus.CONFLICTING_IDEMPOTENCY_KEY));
            long balance = await(fixture.service().balance(player)).balance().orElseThrow().cents();
            assertTrue(balance == 100L || balance == 200L);
            assertEquals(1L, fixture.queryLong("SELECT COUNT(*) FROM money_transactions"));
            assertEquals(2L, fixture.queryLong("SELECT COUNT(*) FROM money_ledger_entries"));
        }
    }

    @Test
    void concurrentDebitsCannotOverspendOneBalance() throws Exception {
        UUID player = new UUID(0L, 720L);
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory)) {
            fixture.start();
            await(fixture.service().credit(
                    new UUID(7L, 720L),
                    player,
                    MoneySystemAccount.SELL_SOURCE,
                    MoneyAmount.parse("1.00"),
                    MoneyTransactionReason.SELL,
                    MoneyMetadata.empty()));

            List<MoneyTransactionResult> results = race(200, index ->
                    fixture.service().debit(
                            new UUID(7L, 10_000L + index),
                            player,
                            MoneySystemAccount.ADMIN_ADJUSTMENTS,
                            MoneyAmount.parse("0.01"),
                            MoneyTransactionReason.ADMIN_ADJUSTMENT,
                            MoneyMetadata.empty()));

            assertEquals(100L, statusCount(results, MoneyTransactionStatus.APPLIED));
            assertEquals(100L, statusCount(results, MoneyTransactionStatus.INSUFFICIENT_FUNDS));
            assertEquals(MoneyAmount.ZERO, await(fixture.service().balance(player)).balance().orElseThrow());
            assertEquals(202L, fixture.queryLong("SELECT COUNT(*) FROM money_ledger_entries"));
            assertEquals(0L, fixture.queryLong(
                    """
                    SELECT COUNT(*)
                    FROM money_balance_projection projection
                    JOIN money_accounts account USING(account_id)
                    WHERE account.kind = 'PLAYER' AND projection.balance_cents < 0
                    """));
            assertTrue(await(fixture.service().reconciliationReport()).healthy());
        }
    }

    @Test
    void oppositeTransfersDoNotDeadlockAndConserveBothBalances() throws Exception {
        UUID alice = new UUID(0L, 730L);
        UUID bob = new UUID(0L, 731L);
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory)) {
            fixture.start();
            await(fixture.service().credit(
                    new UUID(7L, 730L),
                    alice,
                    MoneySystemAccount.SELL_SOURCE,
                    MoneyAmount.parse("100.00"),
                    MoneyTransactionReason.SELL,
                    MoneyMetadata.empty()));
            await(fixture.service().credit(
                    new UUID(7L, 731L),
                    bob,
                    MoneySystemAccount.SELL_SOURCE,
                    MoneyAmount.parse("100.00"),
                    MoneyTransactionReason.SELL,
                    MoneyMetadata.empty()));

            List<MoneyTransactionResult> results = race(400, index -> {
                boolean forward = index % 2 == 0;
                return fixture.service().transfer(
                        new UUID(7L, 20_000L + index),
                        forward ? alice : bob,
                        forward ? bob : alice,
                        MoneyAmount.parse("0.01"),
                        MoneyMetadata.empty());
            });

            assertEquals(400L, statusCount(results, MoneyTransactionStatus.APPLIED));
            assertEquals(MoneyAmount.parse("100.00"), await(fixture.service().balance(alice)).balance().orElseThrow());
            assertEquals(MoneyAmount.parse("100.00"), await(fixture.service().balance(bob)).balance().orElseThrow());
            assertEquals(0L, fixture.queryLong(
                    """
                    SELECT COUNT(*)
                    FROM (
                        SELECT operation_id
                        FROM money_ledger_entries
                        GROUP BY operation_id
                        HAVING COUNT(*) <> 2 OR SUM(delta_cents) <> 0
                    )
                    """));
            assertTrue(await(fixture.service().reconciliationReport()).healthy());
        }
    }

    private List<MoneyTransactionResult> race(
            int taskCount,
            IntFunction<java.util.concurrent.CompletableFuture<MoneyTransactionResult>> operation
    ) throws Exception {
        ExecutorService callers = Executors.newFixedThreadPool(Math.min(32, taskCount));
        CountDownLatch start = new CountDownLatch(1);
        List<Future<MoneyTransactionResult>> futures = new ArrayList<>(taskCount);
        try {
            for (int index = 0; index < taskCount; index++) {
                int task = index;
                futures.add(callers.submit(() -> {
                    if (!start.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Timed out waiting to start Money race.");
                    }
                    return await(operation.apply(task));
                }));
            }
            start.countDown();
            List<MoneyTransactionResult> results = new ArrayList<>(taskCount);
            for (Future<MoneyTransactionResult> future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            start.countDown();
            callers.shutdownNow();
            assertTrue(callers.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    private long statusCount(
            List<MoneyTransactionResult> results,
            MoneyTransactionStatus status
    ) {
        return results.stream().filter(result -> result.status() == status).count();
    }
}
