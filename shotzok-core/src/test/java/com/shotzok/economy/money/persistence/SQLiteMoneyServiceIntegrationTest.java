package com.shotzok.economy.money.persistence;

import static com.shotzok.economy.money.persistence.MoneyTestFixture.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.economy.money.LedgerDirection;
import com.shotzok.economy.money.LedgerPosting;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.MoneyBalanceStatus;
import com.shotzok.economy.money.MoneyIntegrityStatus;
import com.shotzok.economy.money.MoneyMetadata;
import com.shotzok.economy.money.MoneyServiceState;
import com.shotzok.economy.money.MoneyStartupResult;
import com.shotzok.economy.money.MoneySystemAccount;
import com.shotzok.economy.money.MoneyTransactionReason;
import com.shotzok.economy.money.MoneyTransactionResult;
import com.shotzok.economy.money.MoneyTransactionStatus;
import com.shotzok.economy.money.PlayerMoneyAccount;
import com.shotzok.economy.money.config.MoneyConfig;
import com.shotzok.economy.money.config.MoneyIntegrityMode;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(30)
class SQLiteMoneyServiceIntegrationTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void leaderboardQueryIsBoundedStableAndExcludesZeroAndSystemAccounts()
            throws Exception {
        UUID first = UUID.fromString("00000000-0000-0000-0000-000000000011");
        UUID second = UUID.fromString("00000000-0000-0000-0000-000000000012");
        UUID zero = UUID.fromString("00000000-0000-0000-0000-000000000013");
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory)) {
            fixture.start();
            await(fixture.service().balance(zero));
            await(fixture.service().credit(
                    operation(11), second, MoneySystemAccount.SELL_SOURCE,
                    MoneyAmount.parse("12.34"), MoneyTransactionReason.SELL,
                    MoneyMetadata.empty()));
            await(fixture.service().credit(
                    operation(12), first, MoneySystemAccount.SELL_SOURCE,
                    MoneyAmount.parse("12.34"), MoneyTransactionReason.SELL,
                    MoneyMetadata.empty()));

            var result = await(fixture.service().topPlayerBalances(100));

            assertEquals(MoneyBalanceStatus.AVAILABLE, result.status());
            assertEquals(List.of(first, second),
                    result.entries().stream().map(row -> row.playerId()).toList());
            assertEquals(List.of(MoneyAmount.parse("12.34"), MoneyAmount.parse("12.34")),
                    result.entries().stream().map(row -> row.balance()).toList());
            assertFalse(result.entries().stream()
                    .anyMatch(row -> row.playerId().equals(zero)));
            assertEquals(2, result.entries().size());
        }
    }

    @Test
    void playerTransferIsAtomicIdempotentAndNeverCreatesSellReceipts() throws Exception {
        UUID sender = UUID.fromString("00000000-0000-0000-0000-000000000401");
        UUID recipient = UUID.fromString("00000000-0000-0000-0000-000000000402");
        UUID paymentId = operation(401);
        MoneyAmount payment = MoneyAmount.parse("12.34");
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory)) {
            fixture.start();
            await(fixture.service().credit(
                    operation(400),
                    sender,
                    MoneySystemAccount.SELL_SOURCE,
                    MoneyAmount.parse("20.00"),
                    MoneyTransactionReason.SELL,
                    MoneyMetadata.empty()));

            MoneyTransactionResult applied = await(fixture.service().transfer(
                    paymentId, sender, recipient, payment,
                    MoneyMetadata.of(Map.of("command", "pay"))));
            MoneyTransactionResult replay = await(fixture.service().transfer(
                    paymentId, sender, recipient, payment,
                    MoneyMetadata.of(Map.of("command", "pay"))));

            assertEquals(MoneyTransactionStatus.APPLIED, applied.status());
            assertEquals(MoneyTransactionStatus.ALREADY_APPLIED, replay.status());
            assertEquals(MoneyAmount.parse("7.66"),
                    await(fixture.service().balance(sender)).balance().orElseThrow());
            assertEquals(payment,
                    await(fixture.service().balance(recipient)).balance().orElseThrow());
            assertEquals("PLAYER_TRANSFER", fixture.queryString(
                    "SELECT reason_code FROM money_transactions WHERE lower(hex(operation_id)) = '"
                            + paymentId.toString().replace("-", "") + "'"));
            assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM sell_receipts"));
            assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM sell_outbox"));
            assertTrue(await(fixture.service().reconciliationReport()).healthy());
        }
    }

    @Test
    void playerTransferAcceptsTheConfiguredOneTrillionDollarLimitExactly() throws Exception {
        UUID sender = UUID.fromString("00000000-0000-0000-0000-000000000411");
        UUID recipient = UUID.fromString("00000000-0000-0000-0000-000000000412");
        MoneyAmount oneTrillion = MoneyAmount.parse("1000000000000.00");
        MoneyConfig trillionConfig = new MoneyConfig(
                true,
                "Money",
                "$",
                MoneyAmount.ZERO,
                oneTrillion,
                oneTrillion,
                250,
                true,
                8_192,
                10_000,
                MoneyIntegrityMode.QUICK,
                true,
                true,
                3);

        try (MoneyTestFixture fixture = MoneyTestFixture.withConfig(
                temporaryDirectory, trillionConfig)) {
            fixture.start();
            assertEquals(
                    MoneyTransactionStatus.APPLIED,
                    await(fixture.service().credit(
                            operation(410),
                            sender,
                            MoneySystemAccount.SELL_SOURCE,
                            oneTrillion,
                            MoneyTransactionReason.SELL,
                            MoneyMetadata.empty())).status());

            MoneyTransactionResult transfer = await(fixture.service().transfer(
                    operation(411),
                    sender,
                    recipient,
                    oneTrillion,
                    MoneyMetadata.of(Map.of("command", "pay"))));

            assertEquals(MoneyTransactionStatus.APPLIED, transfer.status());
            assertEquals(MoneyAmount.ZERO,
                    await(fixture.service().balance(sender)).balance().orElseThrow());
            assertEquals(oneTrillion,
                    await(fixture.service().balance(recipient)).balance().orElseThrow());
            assertTrue(await(fixture.service().reconciliationReport()).healthy());
        }
    }

    @Test
    void newDatabaseSupportsCreditsDebitsTransfersAndReconciliation() throws Exception {
        UUID alice = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID bob = UUID.fromString("00000000-0000-0000-0000-000000000002");
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory)) {
            MoneyStartupResult startup = fixture.start();
            assertEquals(MoneyServiceState.READY, startup.state(), startup::toString);
            assertTrue(startup.storageHealthy());
            assertEquals(MoneyAmount.ZERO, await(fixture.service().balance(alice)).balance().orElseThrow());

            MoneyTransactionResult credit = await(fixture.service().credit(
                    operation(1),
                    alice,
                    MoneySystemAccount.SELL_SOURCE,
                    MoneyAmount.parse("100.00"),
                    MoneyTransactionReason.SELL,
                    MoneyMetadata.of(Map.of("source", "shop"))));
            MoneyTransactionResult transfer = await(fixture.service().transfer(
                    operation(2),
                    alice,
                    bob,
                    MoneyAmount.parse("25.50"),
                    MoneyMetadata.empty()));
            MoneyTransactionResult debit = await(fixture.service().debit(
                    operation(3),
                    bob,
                    MoneySystemAccount.ADMIN_ADJUSTMENTS,
                    MoneyAmount.parse("0.50"),
                    MoneyTransactionReason.ADMIN_ADJUSTMENT,
                    MoneyMetadata.empty()));

            assertEquals(MoneyTransactionStatus.APPLIED, credit.status());
            assertEquals(MoneyTransactionStatus.APPLIED, transfer.status());
            assertEquals(MoneyTransactionStatus.APPLIED, debit.status());
            assertEquals(MoneyAmount.parse("74.50"), await(fixture.service().balance(alice)).balance().orElseThrow());
            assertEquals(MoneyAmount.parse("25.00"), await(fixture.service().balance(bob)).balance().orElseThrow());

            var integrity = await(fixture.service().reconciliationReport());
            assertEquals(MoneyIntegrityStatus.HEALTHY, integrity.status());
            assertEquals(MoneySystemAccount.values().length + 2L, integrity.accountCount());
            assertEquals(3L, integrity.transactionCount());
            assertEquals(6L, integrity.ledgerEntryCount());
            assertEquals(0L, integrity.balanceMismatchCount());

            assertEquals(0L, fixture.queryLong(
                    "SELECT COALESCE(SUM(delta_cents), 0) FROM money_ledger_entries"));
            assertEquals(0L, fixture.queryLong(
                    """
                    SELECT COUNT(*)
                    FROM (
                        SELECT operation_id
                        FROM money_ledger_entries
                        GROUP BY operation_id
                        HAVING SUM(delta_cents) <> 0
                    )
                    """));
            assertEquals("ok", fixture.queryString("PRAGMA quick_check"));
            assertEquals("wal", fixture.queryString("PRAGMA journal_mode").toLowerCase(java.util.Locale.ROOT));
            assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM pragma_foreign_key_check"));
        }
    }

    @Test
    void auctionTaxReasonAndSinkAreRejectedForEveryLiveWriteShape() throws Exception {
        UUID player = UUID.fromString("00000000-0000-0000-0000-000000000009");
        MoneyAmount amount = MoneyAmount.parse("1.00");
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory)) {
            fixture.start();
            assertEquals(
                    MoneyTransactionStatus.APPLIED,
                    await(fixture.service().credit(
                            operation(7),
                            player,
                            MoneySystemAccount.SELL_SOURCE,
                            MoneyAmount.parse("10.00"),
                            MoneyTransactionReason.SELL,
                            MoneyMetadata.empty())).status());

            MoneyTransactionResult directTax = await(fixture.service().debit(
                    operation(8),
                    player,
                    MoneySystemAccount.AUCTION_TAX_SINK,
                    amount,
                    MoneyTransactionReason.AUCTION_TAX,
                    MoneyMetadata.empty()));
            MoneyTransactionResult settlementToSink = await(fixture.service().applyBalanced(
                    operation(9),
                    MoneyTransactionReason.AUCTION_SETTLEMENT,
                    List.of(
                            new LedgerPosting(
                                    new PlayerMoneyAccount(player),
                                    LedgerDirection.DEBIT,
                                    amount),
                            new LedgerPosting(
                                    MoneySystemAccount.AUCTION_TAX_SINK,
                                    LedgerDirection.CREDIT,
                                    amount)),
                    MoneyMetadata.empty()));

            assertEquals(MoneyTransactionStatus.INVALID_REQUEST, directTax.status());
            assertEquals("DORMANT_TRANSACTION_REASON", directTax.failureCode());
            assertEquals(MoneyTransactionStatus.INVALID_REQUEST, settlementToSink.status());
            assertEquals("REASON_ACCOUNT_MISMATCH", settlementToSink.failureCode());
            assertEquals(
                    MoneyAmount.parse("10.00"),
                    await(fixture.service().balance(player)).balance().orElseThrow());
            assertEquals(2L, fixture.queryLong("SELECT COUNT(*) FROM money_ledger_entries"));
            assertEquals(2L, fixture.queryLong(
                    "SELECT COUNT(*) FROM money_transactions WHERE state = 'REJECTED'"));
            assertEquals(0L, fixture.queryLong(
                    """
                    SELECT projection.balance_cents
                    FROM money_balance_projection projection
                    JOIN money_accounts account USING(account_id)
                    WHERE account.system_code = 'auction_tax_sink'
                    """));
            assertTrue(await(fixture.service().reconciliationReport()).healthy());
        }
    }

    @Test
    void insufficientAndInvalidRequestsAreDurableWithoutLedgerMutation() throws Exception {
        UUID player = UUID.fromString("00000000-0000-0000-0000-000000000010");
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory)) {
            fixture.start();
            await(fixture.service().credit(
                    operation(10),
                    player,
                    MoneySystemAccount.SELL_SOURCE,
                    MoneyAmount.parse("1.00"),
                    MoneyTransactionReason.SELL,
                    MoneyMetadata.empty()));

            UUID insufficientId = operation(11);
            MoneyTransactionResult insufficient = await(fixture.service().debit(
                    insufficientId,
                    player,
                    MoneySystemAccount.ADMIN_ADJUSTMENTS,
                    MoneyAmount.parse("1.01"),
                    MoneyTransactionReason.ADMIN_ADJUSTMENT,
                    MoneyMetadata.empty()));
            MoneyTransactionResult insufficientRetry = await(fixture.service().debit(
                    insufficientId,
                    player,
                    MoneySystemAccount.ADMIN_ADJUSTMENTS,
                    MoneyAmount.parse("1.01"),
                    MoneyTransactionReason.ADMIN_ADJUSTMENT,
                    MoneyMetadata.empty()));
            MoneyTransactionResult zero = await(fixture.service().credit(
                    operation(12),
                    player,
                    MoneySystemAccount.SELL_SOURCE,
                    MoneyAmount.ZERO,
                    MoneyTransactionReason.SELL,
                    MoneyMetadata.empty()));
            MoneyTransactionResult selfTransfer = await(fixture.service().transfer(
                    operation(13),
                    player,
                    player,
                    MoneyAmount.parse("0.01"),
                    MoneyMetadata.empty()));

            assertEquals(MoneyTransactionStatus.INSUFFICIENT_FUNDS, insufficient.status());
            assertEquals(MoneyTransactionStatus.INSUFFICIENT_FUNDS, insufficientRetry.status());
            assertEquals(MoneyTransactionStatus.INVALID_AMOUNT, zero.status());
            assertEquals(MoneyTransactionStatus.INVALID_REQUEST, selfTransfer.status());
            assertEquals(MoneyAmount.parse("1.00"), await(fixture.service().balance(player)).balance().orElseThrow());
            assertEquals(2L, fixture.queryLong("SELECT COUNT(*) FROM money_ledger_entries"));
            assertEquals(4L, fixture.queryLong("SELECT COUNT(*) FROM money_transactions"));
            assertEquals(0L, fixture.queryLong(
                    """
                    SELECT COUNT(*)
                    FROM money_ledger_entries entry
                    JOIN money_transactions transaction_header USING(operation_id)
                    WHERE transaction_header.state = 'REJECTED'
                    """));
        }
    }

    @Test
    void rejectedFirstDebitLeavesAValidZeroRevisionAccountAcrossRestart() throws Exception {
        UUID player = UUID.fromString("00000000-0000-0000-0000-000000000014");
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory)) {
            fixture.start();
            MoneyTransactionResult rejected = await(fixture.service().debit(
                    operation(14),
                    player,
                    MoneySystemAccount.ADMIN_ADJUSTMENTS,
                    MoneyAmount.parse("1.00"),
                    MoneyTransactionReason.ADMIN_ADJUSTMENT,
                    MoneyMetadata.empty()));

            assertEquals(MoneyTransactionStatus.INSUFFICIENT_FUNDS, rejected.status());
            assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM money_ledger_entries"));
            assertEquals(0L, fixture.queryLong(
                    """
                    SELECT revision
                    FROM money_balance_projection projection
                    JOIN money_accounts account USING(account_id)
                    WHERE account.account_key = 'player:%s'
                    """.formatted(player)));
            assertEquals(
                    MoneyIntegrityStatus.HEALTHY,
                    await(fixture.service().reconciliationReport()).status());

            fixture.shutdown();
            MoneyStartupResult restarted = fixture.restart();
            assertEquals(MoneyServiceState.READY, restarted.state());
            assertTrue(restarted.integrityReport().healthy());
            assertEquals(
                    MoneyAmount.ZERO,
                    await(fixture.service().balance(player)).balance().orElseThrow());
        }
    }

    @Test
    void exactRetryAndCanonicalPostingOrderReuseOriginalReceiptWhilePayloadChangesConflict()
            throws Exception {
        UUID player = UUID.fromString("00000000-0000-0000-0000-000000000020");
        UUID transactionId = operation(20);
        MoneyMetadata metadata = MoneyMetadata.of(Map.of("actor", "console", "ticket", "case-20"));
        List<LedgerPosting> postings = List.of(
                new LedgerPosting(
                        MoneySystemAccount.ADMIN_ADJUSTMENTS,
                        LedgerDirection.DEBIT,
                        MoneyAmount.parse("5.00")),
                new LedgerPosting(
                        new PlayerMoneyAccount(player),
                        LedgerDirection.CREDIT,
                        MoneyAmount.parse("5.00")));

        try (MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory)) {
            fixture.start();
            MoneyTransactionResult first = await(fixture.service().applyBalanced(
                    transactionId,
                    MoneyTransactionReason.ADMIN_ADJUSTMENT,
                    postings,
                    metadata));
            MoneyTransactionResult reordered = await(fixture.service().applyBalanced(
                    transactionId,
                    MoneyTransactionReason.ADMIN_ADJUSTMENT,
                    List.of(postings.get(1), postings.get(0)),
                    MoneyMetadata.of(Map.of("ticket", "case-20", "actor", "console"))));
            MoneyTransactionResult conflict = await(fixture.service().applyBalanced(
                    transactionId,
                    MoneyTransactionReason.ADMIN_ADJUSTMENT,
                    postings,
                    MoneyMetadata.of(Map.of("actor", "console", "ticket", "different"))));

            assertEquals(MoneyTransactionStatus.APPLIED, first.status());
            assertEquals(MoneyTransactionStatus.ALREADY_APPLIED, reordered.status());
            assertEquals(MoneyTransactionStatus.APPLIED, reordered.originalStatus());
            assertEquals(first.completedAt(), reordered.completedAt());
            assertEquals(MoneyTransactionStatus.CONFLICTING_IDEMPOTENCY_KEY, conflict.status());
            assertEquals("IDEMPOTENCY_PAYLOAD_CONFLICT", conflict.failureCode());
            assertEquals(MoneyAmount.parse("5.00"), await(fixture.service().balance(player)).balance().orElseThrow());
            assertEquals(1L, fixture.queryLong("SELECT COUNT(*) FROM money_transactions"));
            assertEquals(2L, fixture.queryLong("SELECT COUNT(*) FROM money_ledger_entries"));
            assertEquals(3L, fixture.queryLong("SELECT COUNT(*) FROM money_transaction_attempts"));
        }
    }

    @Test
    void balancedCollectionAppliesAllEntriesAtomically() throws Exception {
        UUID alice = UUID.fromString("00000000-0000-0000-0000-000000000021");
        UUID bob = UUID.fromString("00000000-0000-0000-0000-000000000022");
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory)) {
            fixture.start();
            MoneyTransactionResult result = await(fixture.service().applyBalanced(
                    operation(21),
                    MoneyTransactionReason.ADMIN_ADJUSTMENT,
                    List.of(
                            new LedgerPosting(
                                    MoneySystemAccount.ADMIN_ADJUSTMENTS,
                                    LedgerDirection.DEBIT,
                                    MoneyAmount.parse("3.00")),
                            new LedgerPosting(
                                    new PlayerMoneyAccount(alice),
                                    LedgerDirection.CREDIT,
                                    MoneyAmount.parse("1.00")),
                            new LedgerPosting(
                                    new PlayerMoneyAccount(bob),
                                    LedgerDirection.CREDIT,
                                    MoneyAmount.parse("2.00"))),
                    MoneyMetadata.of(Map.of("reference", "three-way-adjustment"))));

            assertEquals(MoneyTransactionStatus.APPLIED, result.status());
            assertEquals(
                    MoneyAmount.parse("1.00"),
                    await(fixture.service().balance(alice)).balance().orElseThrow());
            assertEquals(
                    MoneyAmount.parse("2.00"),
                    await(fixture.service().balance(bob)).balance().orElseThrow());
            assertEquals(3L, fixture.queryLong("SELECT COUNT(*) FROM money_ledger_entries"));
            assertEquals(0L, fixture.queryLong(
                    "SELECT SUM(delta_cents) FROM money_ledger_entries"));
        }
    }

    @Test
    void committedBalancesAndIdempotencySurviveRestart() throws Exception {
        UUID player = UUID.fromString("00000000-0000-0000-0000-000000000030");
        UUID transactionId = operation(30);
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory)) {
            fixture.start();
            MoneyTransactionResult original = await(fixture.service().credit(
                    transactionId,
                    player,
                    MoneySystemAccount.SELL_SOURCE,
                    MoneyAmount.parse("7.25"),
                    MoneyTransactionReason.SELL,
                    MoneyMetadata.empty()));

            fixture.shutdown();
            fixture.executeSql("VACUUM");
            MoneyStartupResult restarted = fixture.restart();
            MoneyTransactionResult retry = await(fixture.service().credit(
                    transactionId,
                    player,
                    MoneySystemAccount.SELL_SOURCE,
                    MoneyAmount.parse("7.25"),
                    MoneyTransactionReason.SELL,
                    MoneyMetadata.empty()));

            assertEquals(MoneyServiceState.READY, restarted.state());
            assertEquals(MoneyBalanceStatus.AVAILABLE, await(fixture.service().balance(player)).status());
            assertEquals(MoneyAmount.parse("7.25"), await(fixture.service().balance(player)).balance().orElseThrow());
            assertEquals(MoneyTransactionStatus.ALREADY_APPLIED, retry.status());
            assertEquals(original.completedAt(), retry.completedAt());
            assertEquals(1L, fixture.queryLong("SELECT COUNT(*) FROM money_transactions"));
            assertEquals(2L, fixture.queryLong("SELECT COUNT(*) FROM money_ledger_entries"));
            assertNotNull(restarted.integrityReport());
            assertTrue(restarted.integrityReport().healthy());
        }
    }

    @Test
    void busyWriterFailsOneAttemptWithoutPoisoningOrPartiallyMutatingStorage()
            throws Exception {
        UUID player = UUID.fromString("00000000-0000-0000-0000-000000000040");
        UUID operationId = operation(40);
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory)) {
            fixture.start();
            try (Connection blocker = fixture.openInspectionConnection();
                 PreparedStatement begin = blocker.prepareStatement("BEGIN IMMEDIATE");
                 PreparedStatement rollback = blocker.prepareStatement("ROLLBACK")) {
                begin.execute();
                MoneyTransactionResult blocked = await(fixture.service().credit(
                        operationId,
                        player,
                        MoneySystemAccount.SELL_SOURCE,
                        MoneyAmount.parse("1.00"),
                        MoneyTransactionReason.SELL,
                        MoneyMetadata.empty()));

                assertEquals(MoneyTransactionStatus.STORAGE_UNAVAILABLE, blocked.status());
                assertEquals(MoneyServiceState.READY, fixture.service().state());
                assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM money_transactions"));
                rollback.execute();
            }

            MoneyTransactionResult retried = await(fixture.service().credit(
                    operationId,
                    player,
                    MoneySystemAccount.SELL_SOURCE,
                    MoneyAmount.parse("1.00"),
                    MoneyTransactionReason.SELL,
                    MoneyMetadata.empty()));
            assertEquals(
                    MoneyTransactionStatus.APPLIED,
                    retried.status(),
                    () -> "retry=" + retried + " serviceState=" + fixture.service().state());
            assertEquals(
                    MoneyAmount.parse("1.00"),
                    await(fixture.service().balance(player)).balance().orElseThrow());
        }
    }

    @Test
    void configuredLimitsRejectGrowthButAllowAFormerlyValidBalanceToBeReduced()
            throws Exception {
        UUID player = UUID.fromString("00000000-0000-0000-0000-000000000050");
        Path caseDirectory = temporaryDirectory.resolve("lowered limit");
        try (MoneyTestFixture writer = MoneyTestFixture.ready(caseDirectory)) {
            writer.start();
            assertEquals(
                    MoneyTransactionStatus.APPLIED,
                    await(writer.service().credit(
                            operation(50),
                            player,
                            MoneySystemAccount.SELL_SOURCE,
                            MoneyAmount.parse("10.00"),
                            MoneyTransactionReason.SELL,
                            MoneyMetadata.empty())).status());
        }

        MoneyConfig lowered = new MoneyConfig(
                true,
                "Money",
                "$",
                MoneyAmount.ZERO,
                MoneyAmount.parse("5.00"),
                MoneyAmount.parse("5.00"),
                250,
                true,
                8_192,
                10_000,
                MoneyIntegrityMode.QUICK,
                true,
                true,
                3);
        try (MoneyTestFixture fixture = MoneyTestFixture.withConfig(caseDirectory, lowered)) {
            assertEquals(MoneyServiceState.READY, fixture.start().state());
            assertEquals(
                    MoneyAmount.parse("10.00"),
                    await(fixture.service().balance(player)).balance().orElseThrow());
            assertEquals(
                    MoneyTransactionStatus.INVALID_AMOUNT,
                    await(fixture.service().credit(
                            operation(51),
                            player,
                            MoneySystemAccount.SELL_SOURCE,
                            MoneyAmount.parse("5.01"),
                            MoneyTransactionReason.SELL,
                            MoneyMetadata.empty())).status());
            assertEquals(
                    MoneyTransactionStatus.BALANCE_LIMIT_EXCEEDED,
                    await(fixture.service().credit(
                            operation(52),
                            player,
                            MoneySystemAccount.SELL_SOURCE,
                            MoneyAmount.parse("0.01"),
                            MoneyTransactionReason.SELL,
                            MoneyMetadata.empty())).status());
            assertEquals(
                    MoneyTransactionStatus.APPLIED,
                    await(fixture.service().debit(
                            operation(53),
                            player,
                            MoneySystemAccount.ADMIN_ADJUSTMENTS,
                            MoneyAmount.parse("5.00"),
                            MoneyTransactionReason.ADMIN_ADJUSTMENT,
                            MoneyMetadata.empty())).status());
            assertEquals(
                    MoneyAmount.parse("5.00"),
                    await(fixture.service().balance(player)).balance().orElseThrow());
        }
    }

    private UUID operation(long value) {
        return new UUID(0x53484f545a4f4bL, value);
    }
}
