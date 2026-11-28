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
import java.util.Map;
import java.util.SplittableRandom;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

class MoneyReferenceModelTest {
    private static final long SEED = 0x5A07_2026_0730L;
    private static final int OPERATION_COUNT = 5_000;
    private static final int ACCOUNT_COUNT = 12;
    private static final long OPENING_BALANCE_CENTS = 100_000L;

    @TempDir
    Path temporaryDirectory;

    @Test
    @Timeout(120)
    void fiveThousandDeterministicOperationsMatchAnIndependentReferenceModel()
            throws Exception {
        SplittableRandom random = new SplittableRandom(SEED);
        List<UUID> accounts = accounts();
        long[] expectedBalances = new long[ACCOUNT_COUNT];
        List<ModelOperation> history = new ArrayList<>();
        long nextOperation = 1L;
        long appliedUniqueOperations = 0L;

        try (MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory)) {
            fixture.start();
            for (int index = 0; index < ACCOUNT_COUNT; index++) {
                UUID operationId = operation(-1L - index);
                MoneyTransactionResult seeded = await(fixture.service().credit(
                        operationId,
                        accounts.get(index),
                        MoneySystemAccount.SELL_SOURCE,
                        MoneyAmount.ofCents(OPENING_BALANCE_CENTS),
                        MoneyTransactionReason.SELL,
                        MoneyMetadata.of(Map.of("model.seed-account", Integer.toString(index)))));
                assertEquals(MoneyTransactionStatus.APPLIED, seeded.status());
                expectedBalances[index] = OPENING_BALANCE_CENTS;
            }

            for (int step = 0; step < OPERATION_COUNT; step++) {
                int choice = random.nextInt(100);
                if (choice < 10 && !history.isEmpty()) {
                    ModelOperation existing = history.get(random.nextInt(history.size()));
                    MoneyTransactionResult result = execute(fixture, accounts, existing);
                    MoneyTransactionStatus expected =
                            existing.originalStatus() == MoneyTransactionStatus.APPLIED
                                    ? MoneyTransactionStatus.ALREADY_APPLIED
                                    : existing.originalStatus();
                    assertStatus(step, existing, expected, result);
                } else if (choice < 20 && !history.isEmpty()) {
                    ModelOperation existing = history.get(random.nextInt(history.size()));
                    ModelOperation conflict = existing.withAmount(existing.amountCents() + 1L);
                    MoneyTransactionResult result = execute(fixture, accounts, conflict);
                    assertStatus(
                            step,
                            conflict,
                            MoneyTransactionStatus.CONFLICTING_IDEMPOTENCY_KEY,
                            result);
                } else {
                    ModelOperation operation = newOperation(
                            random,
                            nextOperation++,
                            history.size());
                    MoneyTransactionStatus expected = expectedStatus(operation, expectedBalances);
                    MoneyTransactionResult result = execute(fixture, accounts, operation);
                    assertStatus(step, operation, expected, result);
                    if (expected == MoneyTransactionStatus.APPLIED) {
                        applyToModel(operation, expectedBalances);
                        appliedUniqueOperations++;
                    }
                    history.add(operation.withOriginalStatus(expected));
                }

                if ((step + 1) % 500 == 0) {
                    assertBalances(fixture, accounts, expectedBalances, step);
                }
                if (step == 1_666 || step == 3_333) {
                    assertTrue(
                            fixture.restart().storageHealthy(),
                            context(step, null) + "restart integrity failed");
                    assertBalances(fixture, accounts, expectedBalances, step);
                }
            }

            assertEquals(OPERATION_COUNT, 5_000);
            assertBalances(fixture, accounts, expectedBalances, OPERATION_COUNT);
            var integrity = await(fixture.service().reconciliationReport());
            assertTrue(integrity.healthy(), () -> "seed=" + SEED + " " + integrity.violations());

            long expectedTransactions = ACCOUNT_COUNT + history.size();
            long expectedEntries = 2L * (ACCOUNT_COUNT + appliedUniqueOperations);
            assertEquals(
                    expectedTransactions,
                    fixture.queryLong("SELECT COUNT(*) FROM money_transactions"),
                    () -> "seed=" + SEED + " unique transaction count");
            assertEquals(
                    expectedEntries,
                    fixture.queryLong("SELECT COUNT(*) FROM money_ledger_entries"),
                    () -> "seed=" + SEED + " ledger entry count");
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
            assertEquals(0L, fixture.queryLong(
                    """
                    SELECT COUNT(*)
                    FROM money_balance_projection projection
                    JOIN money_accounts account USING(account_id)
                    WHERE account.kind = 'PLAYER' AND projection.balance_cents < 0
                    """));
        }
    }

    private ModelOperation newOperation(
            SplittableRandom random,
            long sequence,
            int historySize
    ) {
        int kindRoll = random.nextInt(100);
        OperationKind kind = kindRoll < 55
                ? OperationKind.TRANSFER
                : kindRoll < 78 ? OperationKind.DEBIT : OperationKind.CREDIT;
        int from = random.nextInt(ACCOUNT_COUNT);
        int to = random.nextInt(ACCOUNT_COUNT - 1);
        if (to >= from) {
            to++;
        }
        long amount = random.nextLong(1L, 5_001L);
        return new ModelOperation(
                operation(sequence),
                kind,
                from,
                to,
                amount,
                MoneyMetadata.of(Map.of("model.step", Integer.toString(historySize))),
                null);
    }

    private MoneyTransactionStatus expectedStatus(
            ModelOperation operation,
            long[] balances
    ) {
        return switch (operation.kind()) {
            case CREDIT -> balances[operation.from()] + operation.amountCents()
                    > MoneyTestFixture.MAXIMUM_BALANCE_CENTS
                    ? MoneyTransactionStatus.BALANCE_LIMIT_EXCEEDED
                    : MoneyTransactionStatus.APPLIED;
            case DEBIT -> balances[operation.from()] < operation.amountCents()
                    ? MoneyTransactionStatus.INSUFFICIENT_FUNDS
                    : MoneyTransactionStatus.APPLIED;
            case TRANSFER -> {
                if (balances[operation.from()] < operation.amountCents()) {
                    yield MoneyTransactionStatus.INSUFFICIENT_FUNDS;
                }
                if (balances[operation.to()] + operation.amountCents()
                        > MoneyTestFixture.MAXIMUM_BALANCE_CENTS) {
                    yield MoneyTransactionStatus.BALANCE_LIMIT_EXCEEDED;
                }
                yield MoneyTransactionStatus.APPLIED;
            }
        };
    }

    private void applyToModel(ModelOperation operation, long[] balances) {
        switch (operation.kind()) {
            case CREDIT -> balances[operation.from()] = Math.addExact(
                    balances[operation.from()],
                    operation.amountCents());
            case DEBIT -> balances[operation.from()] = Math.subtractExact(
                    balances[operation.from()],
                    operation.amountCents());
            case TRANSFER -> {
                balances[operation.from()] = Math.subtractExact(
                        balances[operation.from()],
                        operation.amountCents());
                balances[operation.to()] = Math.addExact(
                        balances[operation.to()],
                        operation.amountCents());
            }
        }
    }

    private MoneyTransactionResult execute(
            MoneyTestFixture fixture,
            List<UUID> accounts,
            ModelOperation operation
    ) throws Exception {
        MoneyAmount amount = MoneyAmount.ofCents(operation.amountCents());
        return switch (operation.kind()) {
            case CREDIT -> await(fixture.service().credit(
                    operation.id(),
                    accounts.get(operation.from()),
                    MoneySystemAccount.SELL_SOURCE,
                    amount,
                    MoneyTransactionReason.SELL,
                    operation.metadata()));
            case DEBIT -> await(fixture.service().debit(
                    operation.id(),
                    accounts.get(operation.from()),
                    MoneySystemAccount.ADMIN_ADJUSTMENTS,
                    amount,
                    MoneyTransactionReason.ADMIN_ADJUSTMENT,
                    operation.metadata()));
            case TRANSFER -> await(fixture.service().transfer(
                    operation.id(),
                    accounts.get(operation.from()),
                    accounts.get(operation.to()),
                    amount,
                    operation.metadata()));
        };
    }

    private void assertStatus(
            int step,
            ModelOperation operation,
            MoneyTransactionStatus expected,
            MoneyTransactionResult actual
    ) {
        assertEquals(
                expected,
                actual.status(),
                () -> context(step, operation)
                        + "expected=" + expected
                        + " actual=" + actual);
    }

    private void assertBalances(
            MoneyTestFixture fixture,
            List<UUID> accounts,
            long[] expected,
            int step
    ) throws Exception {
        for (int index = 0; index < accounts.size(); index++) {
            long actual = await(fixture.service().balance(accounts.get(index)))
                    .balance().orElseThrow().cents();
            int accountIndex = index;
            assertEquals(
                    expected[index],
                    actual,
                    () -> context(step, null)
                            + "account=" + accountIndex
                            + " expected=" + expected[accountIndex]
                            + " actual=" + actual);
        }
    }

    private List<UUID> accounts() {
        List<UUID> accounts = new ArrayList<>();
        for (int index = 0; index < ACCOUNT_COUNT; index++) {
            accounts.add(new UUID(0x4d4f4e4559414343L, index + 1L));
        }
        return List.copyOf(accounts);
    }

    private UUID operation(long sequence) {
        return new UUID(SEED, sequence);
    }

    private String context(int step, ModelOperation operation) {
        return "seed=" + SEED + " step=" + step
                + (operation == null ? " " : " operation=" + operation + " ");
    }

    private enum OperationKind {
        CREDIT,
        DEBIT,
        TRANSFER
    }

    private record ModelOperation(
            UUID id,
            OperationKind kind,
            int from,
            int to,
            long amountCents,
            MoneyMetadata metadata,
            MoneyTransactionStatus originalStatus
    ) {
        ModelOperation withAmount(long nextAmount) {
            return new ModelOperation(
                    id,
                    kind,
                    from,
                    to,
                    nextAmount,
                    metadata,
                    originalStatus);
        }

        ModelOperation withOriginalStatus(MoneyTransactionStatus status) {
            return new ModelOperation(
                    id,
                    kind,
                    from,
                    to,
                    amountCents,
                    metadata,
                    status);
        }
    }
}
