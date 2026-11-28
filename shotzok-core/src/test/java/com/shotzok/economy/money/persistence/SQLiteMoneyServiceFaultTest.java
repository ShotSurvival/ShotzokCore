package com.shotzok.economy.money.persistence;

import static com.shotzok.economy.money.persistence.MoneyTestFixture.await;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.MoneyBalanceStatus;
import com.shotzok.economy.money.MoneyIntegrityStatus;
import com.shotzok.economy.money.MoneyMetadata;
import com.shotzok.economy.money.MoneyServiceState;
import com.shotzok.economy.money.MoneySystemAccount;
import com.shotzok.economy.money.MoneyTransactionReason;
import com.shotzok.economy.money.MoneyTransactionResult;
import com.shotzok.economy.money.MoneyTransactionStatus;
import com.shotzok.economy.money.routing.MoneyRoutingGate;
import com.shotzok.economy.money.routing.MoneyRoutingReport;
import com.shotzok.economy.money.routing.MoneyRoutingStatus;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(30)
class SQLiteMoneyServiceFaultTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void everyPreCommitFaultRollsBackAndTheSameIdCanThenApplyOnce() throws Exception {
        List<MoneyStoreFaultInjector.FaultPoint> points = List.of(
                MoneyStoreFaultInjector.FaultPoint.AFTER_TRANSACTION_HEADER,
                MoneyStoreFaultInjector.FaultPoint.AFTER_FIRST_LEDGER_ENTRY,
                MoneyStoreFaultInjector.FaultPoint.BEFORE_COMMIT);

        for (int index = 0; index < points.size(); index++) {
            MoneyStoreFaultInjector.FaultPoint point = points.get(index);
            FailOnceInjector injector = new FailOnceInjector(point);
            Path caseDirectory = temporaryDirectory.resolve("fault-" + point.name());
            UUID player = new UUID(0L, 100L + index);
            UUID operationId = new UUID(1L, 100L + index);
            try (MoneyTestFixture fixture = MoneyTestFixture.ready(caseDirectory, injector)) {
                fixture.start();
                MoneyTransactionResult failed = await(fixture.service().credit(
                        operationId,
                        player,
                        MoneySystemAccount.SELL_SOURCE,
                        MoneyAmount.parse("3.00"),
                        MoneyTransactionReason.SELL,
                        MoneyMetadata.empty()));

                assertEquals(
                        MoneyTransactionStatus.STORAGE_UNAVAILABLE,
                        failed.status(),
                        () -> "Unexpected result at " + point);
                var unavailableBalance = await(fixture.service().balance(player));
                assertEquals(
                        MoneyBalanceStatus.STORAGE_UNAVAILABLE,
                        unavailableBalance.status(),
                        () -> "Failed storage exposed a balance at " + point);
                assertTrue(unavailableBalance.balance().isEmpty());
                assertEquals(
                        0L,
                        fixture.queryLong("SELECT COUNT(*) FROM money_transactions"),
                        () -> "Header survived rollback at " + point);
                assertEquals(
                        0L,
                        fixture.queryLong("SELECT COUNT(*) FROM money_ledger_entries"),
                        () -> "Ledger entry survived rollback at " + point);
                assertEquals(
                        MoneyServiceState.FAILED,
                        fixture.service().state(),
                        () -> "Unexpected SQL faults must fail closed at " + point);
                assertEquals(
                        MoneyServiceState.READY,
                        fixture.restart().state(),
                        () -> "Clean restart did not recover after rolled-back " + point);
                assertEquals(
                        MoneyAmount.ZERO,
                        await(fixture.service().balance(player)).balance().orElseThrow(),
                        () -> "Balance changed after restarting " + point);

                MoneyTransactionResult retry = await(fixture.service().credit(
                        operationId,
                        player,
                        MoneySystemAccount.SELL_SOURCE,
                        MoneyAmount.parse("3.00"),
                        MoneyTransactionReason.SELL,
                        MoneyMetadata.empty()));
                assertEquals(
                        MoneyTransactionStatus.APPLIED,
                        retry.status(),
                        () -> "Retry failed after " + point
                                + " state=" + fixture.service().state()
                                + " result=" + retry);
                assertEquals(MoneyAmount.parse("3.00"), await(fixture.service().balance(player)).balance().orElseThrow());
                assertEquals(1L, fixture.queryLong("SELECT COUNT(*) FROM money_transactions"));
                assertEquals(2L, fixture.queryLong("SELECT COUNT(*) FROM money_ledger_entries"));
            }
        }
    }

    @Test
    void acknowledgementLossAfterCommitResolvesFromTheStoredOperation() throws Exception {
        UUID player = new UUID(0L, 200L);
        UUID operationId = new UUID(2L, 200L);
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(
                temporaryDirectory,
                new FailOnceInjector(MoneyStoreFaultInjector.FaultPoint.AFTER_COMMIT))) {
            fixture.start();

            MoneyTransactionResult result = await(fixture.service().credit(
                    operationId,
                    player,
                    MoneySystemAccount.SELL_SOURCE,
                    MoneyAmount.parse("4.00"),
                    MoneyTransactionReason.SELL,
                    MoneyMetadata.empty()));
            MoneyTransactionResult retry = await(fixture.service().credit(
                    operationId,
                    player,
                    MoneySystemAccount.SELL_SOURCE,
                    MoneyAmount.parse("4.00"),
                    MoneyTransactionReason.SELL,
                    MoneyMetadata.empty()));

            assertEquals(MoneyTransactionStatus.APPLIED, result.status());
            assertEquals(MoneyTransactionStatus.ALREADY_APPLIED, retry.status());
            assertEquals(result.completedAt(), retry.completedAt());
            assertEquals(MoneyAmount.parse("4.00"), await(fixture.service().balance(player)).balance().orElseThrow());
            assertEquals(1L, fixture.queryLong("SELECT COUNT(*) FROM money_transactions"));
            assertEquals(2L, fixture.queryLong("SELECT COUNT(*) FROM money_ledger_entries"));
        }
    }

    @Test
    void ambiguousCommitAcknowledgementHasExplicitResultAndSameIdRecoversAfterRestart()
            throws Exception {
        Path root = temporaryDirectory.resolve("ambiguous commit acknowledgement");
        UUID player = new UUID(0L, 201L);
        UUID operationId = new UUID(2L, 201L);
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(
                root,
                new FailOnceInjector(
                        MoneyStoreFaultInjector.FaultPoint
                                .AFTER_DURABLE_COMMIT_BEFORE_ACKNOWLEDGEMENT))) {
            assertEquals(MoneyServiceState.READY, fixture.start().state());

            MoneyTransactionResult result = await(fixture.service().credit(
                    operationId,
                    player,
                    MoneySystemAccount.SELL_SOURCE,
                    MoneyAmount.parse("4.25"),
                    MoneyTransactionReason.SELL,
                    MoneyMetadata.empty()));

            assertEquals(MoneyTransactionStatus.COMMIT_OUTCOME_UNKNOWN, result.status());
            assertEquals("COMMIT_OUTCOME_UNKNOWN", result.failureCode());
            assertEquals(MoneyServiceState.FAILED, fixture.service().state());
        }

        try (MoneyTestFixture recovery = MoneyTestFixture.ready(root)) {
            assertEquals(MoneyServiceState.READY, recovery.start().state());
            MoneyTransactionResult retry = await(recovery.service().credit(
                    operationId,
                    player,
                    MoneySystemAccount.SELL_SOURCE,
                    MoneyAmount.parse("4.25"),
                    MoneyTransactionReason.SELL,
                    MoneyMetadata.empty()));
            assertEquals(MoneyTransactionStatus.ALREADY_APPLIED, retry.status());
            assertEquals(
                    MoneyAmount.parse("4.25"),
                    await(recovery.service().balance(player)).balance().orElseThrow());
        }
    }

    @Test
    void startupRoutingConflictCreatesOnlySchemaAndExposesNoBalanceOrMutation() throws Exception {
        MoneyRoutingGate gate = new MoneyRoutingGate();
        gate.update(conflictReport());
        UUID player = new UUID(0L, 300L);
        try (MoneyTestFixture fixture = MoneyTestFixture.withGate(temporaryDirectory, gate)) {
            var startup = fixture.start();

            assertEquals(MoneyServiceState.ROUTING_CONFLICT, startup.state());
            assertTrue(startup.storageHealthy());
            var blockedBalance = await(fixture.service().balance(player));
            assertEquals(MoneyBalanceStatus.ROUTING_CONFLICT, blockedBalance.status());
            assertTrue(blockedBalance.balance().isEmpty());
            assertEquals(
                    MoneyTransactionStatus.ROUTING_CONFLICT,
                    await(fixture.service().credit(
                            new UUID(3L, 300L),
                            player,
                            MoneySystemAccount.SELL_SOURCE,
                            MoneyAmount.parse("1.00"),
                            MoneyTransactionReason.SELL,
                            MoneyMetadata.empty())).status());
            assertEquals(MoneySchema.LATEST_VERSION, fixture.queryLong("PRAGMA user_version"));
            assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM money_transactions"));
            assertEquals(0L, fixture.queryLong(
                    "SELECT COUNT(*) FROM money_accounts WHERE kind = 'PLAYER'"));
        }
    }

    @Test
    void lateRoutingCollisionInvalidatesQueuedAndInFlightPermitsBeforeCommit() throws Exception {
        BlockingHeaderInjector injector = new BlockingHeaderInjector();
        UUID firstPlayer = new UUID(0L, 401L);
        UUID secondPlayer = new UUID(0L, 402L);
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory, injector)) {
            fixture.start();
            CompletableFuture<MoneyTransactionResult> inFlight = fixture.service().credit(
                    new UUID(4L, 401L),
                    firstPlayer,
                    MoneySystemAccount.SELL_SOURCE,
                    MoneyAmount.parse("1.00"),
                    MoneyTransactionReason.SELL,
                    MoneyMetadata.empty());
            assertTrue(injector.awaitEntered(), "Money transaction did not reach the controlled point");

            CompletableFuture<MoneyTransactionResult> queued = fixture.service().credit(
                    new UUID(4L, 402L),
                    secondPlayer,
                    MoneySystemAccount.SELL_SOURCE,
                    MoneyAmount.parse("1.00"),
                    MoneyTransactionReason.SELL,
                    MoneyMetadata.empty());
            fixture.gate().update(conflictReport());
            fixture.service().routingChanged();
            injector.release();

            assertEquals(MoneyTransactionStatus.ROUTING_CONFLICT, await(inFlight).status());
            assertEquals(MoneyTransactionStatus.ROUTING_CONFLICT, await(queued).status());
            assertEquals(MoneyServiceState.ROUTING_CONFLICT, fixture.service().state());
            assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM money_transactions"));
            assertEquals(0L, fixture.queryLong(
                    "SELECT COUNT(*) FROM money_accounts WHERE kind = 'PLAYER'"));
        } finally {
            injector.release();
        }
    }

    @Test
    void fatalWorkerFailureRejectsAlreadyQueuedMutations() throws Exception {
        BlockingFailureInjector injector = new BlockingFailureInjector();
        UUID firstPlayer = new UUID(0L, 450L);
        UUID queuedPlayer = new UUID(0L, 451L);
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory, injector)) {
            fixture.start();
            CompletableFuture<MoneyTransactionResult> first = fixture.service().credit(
                    new UUID(4L, 450L),
                    firstPlayer,
                    MoneySystemAccount.SELL_SOURCE,
                    MoneyAmount.parse("1.00"),
                    MoneyTransactionReason.SELL,
                    MoneyMetadata.empty());
            assertTrue(injector.awaitEntered());
            CompletableFuture<MoneyTransactionResult> queued = fixture.service().credit(
                    new UUID(4L, 451L),
                    queuedPlayer,
                    MoneySystemAccount.SELL_SOURCE,
                    MoneyAmount.parse("1.00"),
                    MoneyTransactionReason.SELL,
                    MoneyMetadata.empty());

            injector.release();

            assertEquals(MoneyTransactionStatus.STORAGE_UNAVAILABLE, await(first).status());
            assertEquals(MoneyTransactionStatus.STORAGE_UNAVAILABLE, await(queued).status());
            assertEquals(MoneyServiceState.FAILED, fixture.service().state());
            assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM money_transactions"));
            assertEquals(0L, fixture.queryLong(
                    "SELECT COUNT(*) FROM money_accounts WHERE kind = 'PLAYER'"));
        } finally {
            injector.release();
        }
    }

    @Test
    void balanceProjectionMismatchFailsClosedOnRestartWithoutRepair() throws Exception {
        UUID player = new UUID(0L, 500L);
        MoneyTestFixture writer = MoneyTestFixture.ready(temporaryDirectory);
        try {
            writer.start();
            await(writer.service().credit(
                    new UUID(5L, 500L),
                    player,
                    MoneySystemAccount.SELL_SOURCE,
                    MoneyAmount.parse("9.00"),
                    MoneyTransactionReason.SELL,
                    MoneyMetadata.empty()));
            writer.shutdown();
            writer.executeSql(
                    """
                    UPDATE money_balance_projection
                    SET balance_cents = balance_cents + 1
                    WHERE account_id = (
                        SELECT account_id
                        FROM money_accounts
                        WHERE account_key = 'player:%s'
                    )
                    """.formatted(player));

            try (MoneyTestFixture reader = MoneyTestFixture.ready(temporaryDirectory)) {
                var startup = reader.start();
                assertEquals(MoneyServiceState.FAILED, startup.state());
                assertEquals(MoneyIntegrityStatus.CORRUPT, startup.integrityReport().status());
                assertTrue(startup.integrityReport().balanceMismatchCount() > 0L);
                var blockedBalance = await(reader.service().balance(player));
                assertEquals(MoneyBalanceStatus.STORAGE_UNAVAILABLE, blockedBalance.status());
                assertTrue(blockedBalance.balance().isEmpty());
                assertEquals(901L, reader.queryLong(
                        """
                        SELECT projection.balance_cents
                        FROM money_balance_projection projection
                        JOIN money_accounts account USING(account_id)
                        WHERE account.account_key = 'player:%s'
                        """.formatted(player)));
            }
        } finally {
            writer.close();
        }
    }

    @Test
    void missingRuntimeProjectionFailsClosedInsteadOfReturningAFalseZeroBalance() throws Exception {
        UUID player = new UUID(0L, 510L);
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(
                temporaryDirectory.resolve("missing runtime projection"))) {
            fixture.start();
            await(fixture.service().credit(
                    new UUID(5L, 510L),
                    player,
                    MoneySystemAccount.SELL_SOURCE,
                    MoneyAmount.parse("9.00"),
                    MoneyTransactionReason.SELL,
                    MoneyMetadata.empty()));
            fixture.executeSql(
                    """
                    DELETE FROM money_balance_projection
                    WHERE account_id = (
                        SELECT account_id
                        FROM money_accounts
                        WHERE account_key = 'player:%s'
                    )
                    """.formatted(player));

            var balance = await(fixture.service().balance(player));
            assertEquals(MoneyBalanceStatus.STORAGE_UNAVAILABLE, balance.status());
            assertTrue(balance.balance().isEmpty());
            assertEquals(MoneyServiceState.FAILED, fixture.service().state());
        }
    }

    @Test
    void projectionLineageMismatchFailsClosedOnRestart() throws Exception {
        UUID player = new UUID(0L, 520L);
        Path caseDirectory = temporaryDirectory.resolve("projection lineage");
        MoneyTestFixture writer = MoneyTestFixture.ready(caseDirectory);
        try {
            writer.start();
            await(writer.service().credit(
                    new UUID(5L, 520L),
                    player,
                    MoneySystemAccount.SELL_SOURCE,
                    MoneyAmount.parse("4.00"),
                    MoneyTransactionReason.SELL,
                    MoneyMetadata.empty()));
            writer.shutdown();
            writer.executeSql(
                    """
                    UPDATE money_balance_projection
                    SET revision = revision + 1
                    WHERE account_id = (
                        SELECT account_id
                        FROM money_accounts
                        WHERE account_key = 'player:%s'
                    )
                    """.formatted(player));

            try (MoneyTestFixture reader = MoneyTestFixture.ready(caseDirectory)) {
                var startup = reader.start();
                assertEquals(MoneyServiceState.FAILED, startup.state());
                assertEquals(MoneyIntegrityStatus.CORRUPT, startup.integrityReport().status());
                assertTrue(startup.integrityReport().violations().stream().anyMatch(
                        violation -> violation.contains("Projection lineage")));
            }
        } finally {
            writer.close();
        }
    }

    @Test
    void transactionAttemptTamperingFailsClosedOnRestart() throws Exception {
        Path caseDirectory = temporaryDirectory.resolve("attempt tamper");
        MoneyTestFixture writer = MoneyTestFixture.ready(caseDirectory);
        try {
            writer.start();
            await(writer.service().credit(
                    new UUID(5L, 530L),
                    new UUID(0L, 530L),
                    MoneySystemAccount.SELL_SOURCE,
                    MoneyAmount.parse("4.00"),
                    MoneyTransactionReason.SELL,
                    MoneyMetadata.empty()));
            writer.shutdown();
            writer.executeSql("DROP TRIGGER money_attempts_immutable_update");
            writer.executeSql(
                    "UPDATE money_transaction_attempts SET payload_hash = zeroblob(32)");
            writer.executeSql(MoneySchema.expectedSchemaObjects()
                    .get("money_attempts_immutable_update")
                    .sql());

            try (MoneyTestFixture reader = MoneyTestFixture.ready(caseDirectory)) {
                var startup = reader.start();
                assertEquals(MoneyServiceState.FAILED, startup.state());
                assertEquals(MoneyIntegrityStatus.CORRUPT, startup.integrityReport().status());
                assertTrue(startup.integrityReport().violations().stream().anyMatch(
                        violation -> violation.contains("attempt")));
            }
        } finally {
            writer.close();
        }
    }

    @Test
    void integrityHistoryTamperingFailsClosedOnRestart() throws Exception {
        Path caseDirectory = temporaryDirectory.resolve("integrity history tamper");
        MoneyTestFixture writer = MoneyTestFixture.ready(caseDirectory);
        try {
            writer.start();
            writer.shutdown();
            writer.executeSql("DROP TRIGGER money_integrity_history_immutable_update");
            writer.executeSql(
                    """
                    UPDATE money_integrity_history
                    SET status = 'CORRUPT', mismatch_count = 1, summary = 'tampered'
                    """);
            writer.executeSql(MoneySchema.expectedSchemaObjects()
                    .get("money_integrity_history_immutable_update")
                    .sql());

            try (MoneyTestFixture reader = MoneyTestFixture.ready(caseDirectory)) {
                var startup = reader.start();
                assertEquals(MoneyServiceState.FAILED, startup.state());
                assertEquals(MoneyIntegrityStatus.CORRUPT, startup.integrityReport().status());
                assertTrue(startup.integrityReport().violations().stream().anyMatch(
                        violation -> violation.contains("Integrity history")));
            }
        } finally {
            writer.close();
        }
    }

    @Test
    void ledgerEntryRedirectedFromItsCanonicalRequestIsDetected() throws Exception {
        UUID player = new UUID(0L, 550L);
        Path caseDirectory = temporaryDirectory.resolve("request tamper");
        MoneyTestFixture writer = MoneyTestFixture.ready(caseDirectory);
        try {
            writer.start();
            await(writer.service().credit(
                    new UUID(5L, 550L),
                    player,
                    MoneySystemAccount.SELL_SOURCE,
                    MoneyAmount.parse("2.00"),
                    MoneyTransactionReason.SELL,
                    MoneyMetadata.empty()));
            writer.shutdown();
            writer.executeSql("DROP TRIGGER money_requests_immutable_update");
            writer.executeSql(
                    """
                    UPDATE money_transaction_requests
                    SET direction = 'DEBIT'
                    WHERE kind = 'PLAYER'
                    """);
            writer.executeSql(MoneySchema.expectedSchemaObjects()
                    .get("money_requests_immutable_update")
                    .sql());

            try (MoneyTestFixture reader = MoneyTestFixture.ready(caseDirectory)) {
                var startup = reader.start();
                assertEquals(MoneyServiceState.FAILED, startup.state());
                assertEquals(MoneyIntegrityStatus.CORRUPT, startup.integrityReport().status());
                assertTrue(startup.integrityReport().violations().stream().anyMatch(
                        violation -> violation.contains("canonical payload")
                                || violation.contains("immutable request")));
            }
        } finally {
            writer.close();
        }
    }

    @Test
    void forgedMigrationHistoryFailsRuntimeReconciliationClosed() throws Exception {
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory)) {
            fixture.start();
            fixture.executeSql(
                    String.format(java.util.Locale.ROOT, """
                    INSERT INTO money_schema_migrations(
                        version, name, checksum_sha256, applied_at_ms
                    ) VALUES (%d, 'forged-history', zeroblob(32), 0)
                    """, MoneySchema.LATEST_VERSION + 1));

            var report = await(fixture.service().reconciliationReport());
            assertEquals(MoneyIntegrityStatus.UNAVAILABLE, report.status());
            assertTrue(report.violations().stream().anyMatch(
                    violation -> violation.contains("extra or missing rows")));
            assertEquals(MoneyServiceState.FAILED, fixture.service().state());
        }
    }

    @Test
    void corruptEmptyAndInaccessibleDatabasePathsFailClosedWithoutReplacement() throws Exception {
        byte[] corrupt = new byte[]{0x53, 0x48, 0x4f, 0x54, 0x5a, 0x4f, 0x4b};
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(
                temporaryDirectory.resolve("corrupt"))) {
            Files.createDirectories(fixture.databasePath().getParent());
            Files.write(fixture.databasePath(), corrupt);

            assertEquals(MoneyServiceState.FAILED, fixture.start().state());
            assertArrayEquals(corrupt, Files.readAllBytes(fixture.databasePath()));
        }

        try (MoneyTestFixture fixture = MoneyTestFixture.ready(
                temporaryDirectory.resolve("empty"))) {
            Files.createDirectories(fixture.databasePath().getParent());
            Files.createFile(fixture.databasePath());

            assertEquals(MoneyServiceState.FAILED, fixture.start().state());
            assertEquals(0L, Files.size(fixture.databasePath()));
        }

        try (MoneyTestFixture fixture = MoneyTestFixture.ready(
                temporaryDirectory.resolve("inaccessible"))) {
            Files.createDirectories(fixture.root());
            Files.writeString(fixture.root().resolve("data"), "blocks economy directory");

            assertEquals(MoneyServiceState.FAILED, fixture.start().state());
            assertFalse(Files.exists(fixture.databasePath()));
        }
    }

    @Test
    void validForeignSqliteDatabaseIsRejectedWithoutChangingBytesOrJournalMode()
            throws Exception {
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(
                temporaryDirectory.resolve("foreign sqlite"))) {
            Files.createDirectories(fixture.databasePath().getParent());
            Class.forName("org.sqlite.JDBC");
            try (Connection connection =
                         DriverManager.getConnection("jdbc:sqlite:" + fixture.databasePath());
                 Statement statement = connection.createStatement()) {
                statement.execute("PRAGMA journal_mode = DELETE");
                statement.execute("CREATE TABLE owner_data(value TEXT NOT NULL)");
                statement.execute("INSERT INTO owner_data(value) VALUES ('preserve-me')");
            }
            byte[] before = Files.readAllBytes(fixture.databasePath());

            assertEquals(MoneyServiceState.FAILED, fixture.start().state());
            assertArrayEquals(before, Files.readAllBytes(fixture.databasePath()));

            try (Connection connection =
                         DriverManager.getConnection("jdbc:sqlite:" + fixture.databasePath());
                 Statement statement = connection.createStatement();
                 ResultSet journal = statement.executeQuery("PRAGMA journal_mode")) {
                assertTrue(journal.next());
                assertEquals("delete", journal.getString(1).toLowerCase(java.util.Locale.ROOT));
            }
            try (Connection connection =
                         DriverManager.getConnection("jdbc:sqlite:" + fixture.databasePath());
                 Statement statement = connection.createStatement();
                 ResultSet data = statement.executeQuery("SELECT value FROM owner_data")) {
                assertTrue(data.next());
                assertEquals("preserve-me", data.getString(1));
            }
        }
    }

    @Test
    void startupLinkageFailureCompletesFailedAndReleasesStorageOwnership()
            throws Exception {
        Path root = temporaryDirectory.resolve("startup linkage failure");
        MoneyStoreFaultInjector linkageFailure = point -> {
            if (point == MoneyStoreFaultInjector.FaultPoint.AFTER_PROCESS_LOCK) {
                throw new LinkageError("simulated sqlite native linkage failure");
            }
        };
        try (MoneyTestFixture failing = MoneyTestFixture.ready(root, linkageFailure)) {
            var result = failing.start();
            assertEquals(MoneyServiceState.FAILED, result.state());
            assertTrue(result.diagnostic().contains("linkage failure"));
        }

        try (MoneyTestFixture recovery = MoneyTestFixture.ready(root)) {
            assertEquals(MoneyServiceState.READY, recovery.start().state());
        }
    }

    private MoneyRoutingReport conflictReport() {
        return new MoneyRoutingReport(
                MoneyRoutingStatus.CONFLICT,
                MoneyTestFixture.NOW,
                List.of("external /money"),
                List.of("remove external route"));
    }

    private static final class FailOnceInjector implements MoneyStoreFaultInjector {
        private final FaultPoint target;
        private final AtomicBoolean failed = new AtomicBoolean();

        private FailOnceInjector(FaultPoint target) {
            this.target = target;
        }

        @Override
        public void at(FaultPoint point) throws SQLException {
            if (point == target && failed.compareAndSet(false, true)) {
                throw new SQLException("Injected " + point);
            }
        }
    }

    private static final class BlockingHeaderInjector implements MoneyStoreFaultInjector {
        private final AtomicBoolean first = new AtomicBoolean(true);
        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);

        @Override
        public void at(FaultPoint point) throws SQLException {
            if (point != FaultPoint.AFTER_TRANSACTION_HEADER
                    || !first.compareAndSet(true, false)) {
                return;
            }
            entered.countDown();
            try {
                if (!release.await(5, TimeUnit.SECONDS)) {
                    throw new SQLException("Timed out waiting to release controlled Money transaction.");
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new SQLException("Controlled Money transaction was interrupted.", exception);
            }
        }

        boolean awaitEntered() throws InterruptedException {
            return entered.await(5, TimeUnit.SECONDS);
        }

        void release() {
            release.countDown();
        }
    }

    private static final class BlockingFailureInjector implements MoneyStoreFaultInjector {
        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private final AtomicBoolean first = new AtomicBoolean(true);

        @Override
        public void at(FaultPoint point) throws SQLException {
            if (point != FaultPoint.AFTER_TRANSACTION_HEADER
                    || !first.compareAndSet(true, false)) {
                return;
            }
            entered.countDown();
            try {
                if (!release.await(5, TimeUnit.SECONDS)) {
                    throw new SQLException("Timed out waiting to inject fatal Money failure.");
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new SQLException("Fatal Money fault injector was interrupted.", exception);
            }
            throw new SQLException("Injected fatal queued-operation failure.");
        }

        private boolean awaitEntered() throws InterruptedException {
            return entered.await(5, TimeUnit.SECONDS);
        }

        private void release() {
            release.countDown();
        }
    }
}
