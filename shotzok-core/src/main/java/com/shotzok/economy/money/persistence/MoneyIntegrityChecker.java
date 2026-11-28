package com.shotzok.economy.money.persistence;

import com.shotzok.economy.money.LedgerDirection;
import com.shotzok.economy.money.LedgerPosting;
import com.shotzok.economy.money.MoneyAccountRef;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.MoneyIntegrityReport;
import com.shotzok.economy.money.MoneyIntegrityStatus;
import com.shotzok.economy.money.MoneyMetadata;
import com.shotzok.economy.money.MoneyOperationType;
import com.shotzok.economy.money.MoneySystemAccount;
import com.shotzok.economy.money.MoneyTransactionReason;
import com.shotzok.economy.money.MoneyTransactionRequest;
import com.shotzok.economy.money.MoneyTransactionStatus;
import com.shotzok.economy.money.PlayerMoneyAccount;
import com.shotzok.economy.money.persistence.MoneyPayloadCodec.CanonicalMoneyRequest;
import com.shotzok.economy.sell.SellPayloadCodec;
import com.shotzok.economy.sell.SellPreparedItem;
import com.shotzok.economy.sell.SellPreparedSale;
import com.shotzok.economy.sell.SellSagaSnapshot;
import com.shotzok.economy.sell.SellSagaState;
import com.shotzok.economy.sell.SellInventorySnapshot;
import java.math.BigInteger;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

final class MoneyIntegrityChecker {
    private static final int MAXIMUM_REPORTED_VIOLATIONS = 100;

    private final Connection connection;
    private final MoneyPayloadCodec payloadCodec;
    private final Clock clock;
    private final MoneyTransactionValidator structuralValidator =
            new MoneyTransactionValidator(MoneyAmount.HARD_MAX_CENTS);
    private final List<String> violations = new ArrayList<>();
    private boolean violationsTruncated;
    private long balanceMismatchCount;

    MoneyIntegrityChecker(
            Connection connection,
            MoneyPayloadCodec payloadCodec,
            Clock clock
    ) {
        this.connection = connection;
        this.payloadCodec = payloadCodec;
        this.clock = clock;
    }

    MoneyIntegrityReport check(String checkType) throws SQLException {
        violations.clear();
        violationsTruncated = false;
        balanceMismatchCount = 0L;

        int schemaVersion = MoneySql.queryInt(connection, "PRAGMA user_version");
        Map<Long, AccountProjection> accounts = loadAccounts();
        validateSystemAccounts(accounts, schemaVersion);
        validateAuditMetadata();
        long transactionCount = validateTransactions();
        validateTransactionAttempts();
        long ledgerEntryCount = validateLedgerAndProjections(accounts);
        validateGlobalProjectionTotal(accounts);
        validateIntegrityHistory(accounts.size(), transactionCount, ledgerEntryCount);
        if (schemaVersion >= 2) {
            validateSellState();
        }
        if (schemaVersion >= 5) {
            validateNativeSellState();
        }
        if (schemaVersion >= 6) {
            validateBountyState();
        }
        if (schemaVersion >= 10) {
            for (String failure : CashSqlStore.integrity(connection)) violation(failure);
            try (var statement = connection.createStatement(); var rows = statement.executeQuery("""
                    SELECT t.accrued_at_ms, t.accrual_numerator, p.balance_cents, a.created_at_ms
                    FROM bank_tax_accounts t JOIN money_accounts a USING(player_uuid)
                    JOIN money_balance_projection p USING(account_id)
                    """)) {
                while (rows.next()) {
                    try {
                        if (!rows.getString(2).matches("0|[1-9][0-9]{0,31}") || rows.getLong(1) < rows.getLong(4)) {
                            violation("Invalid bank tax accrual identity"); continue;
                        }
                        new com.shotzok.economy.bank.BankTaxAccrual.State(rows.getLong(1), rows.getLong(3), new BigInteger(rows.getString(2)));
                    } catch (IllegalArgumentException invalid) { violation("Invalid bank tax accrual balance"); }
                }
            }
        }

        MoneyIntegrityStatus status = violations.isEmpty()
                ? MoneyIntegrityStatus.HEALTHY
                : MoneyIntegrityStatus.CORRUPT;
        return new MoneyIntegrityReport(
                status,
                Instant.ofEpochMilli(Math.max(0L, clock.millis())),
                accounts.size(),
                transactionCount,
                ledgerEntryCount,
                balanceMismatchCount,
                violations,
                violationsTruncated);
    }

    private Map<Long, AccountProjection> loadAccounts() throws SQLException {
        Map<Long, AccountProjection> accounts = new LinkedHashMap<>();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT account.account_id, account.account_key, account.kind,
                       account.player_uuid, account.system_code, account.system_policy,
                       account.state, account.blocked_reason, account.created_at_ms,
                       projection.balance_cents,
                       projection.revision, projection.last_operation_id,
                       projection.updated_at_ms
                FROM money_accounts account
                LEFT JOIN money_balance_projection projection
                    ON projection.account_id = account.account_id
                ORDER BY account.account_id
                """);
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                long accountId = result.getLong("account_id");
                Object rawBalance = result.getObject("balance_cents");
                if (rawBalance == null) {
                    violation("Account " + accountId + " has no balance projection.");
                    continue;
                }
                long balance = result.getLong("balance_cents");
                AccountProjection account = new AccountProjection(
                        accountId,
                        result.getString("account_key"),
                        result.getString("kind"),
                        result.getBytes("player_uuid"),
                        result.getString("system_code"),
                        result.getString("system_policy"),
                        result.getString("state"),
                        result.getString("blocked_reason"),
                        result.getLong("created_at_ms"),
                        balance,
                        result.getLong("revision"),
                        result.getBytes("last_operation_id"),
                        result.getLong("updated_at_ms"));
                if (accounts.put(accountId, account) != null) {
                    violation("Duplicate account ID " + accountId + ".");
                }
                if ("PLAYER".equals(account.kind()) && balance < 0L) {
                    balanceViolation("Player account " + account.accountKey() + " is negative.");
                }
                validateAccountIdentity(account);
                if (balance < -MoneyAmount.HARD_MAX_CENTS || balance > MoneyAmount.HARD_MAX_CENTS) {
                    balanceViolation("Account " + account.accountKey() + " exceeds the hard Money ceiling.");
                }
                if ("SOURCE_ONLY".equals(account.systemPolicy()) && balance > 0L) {
                    balanceViolation("Source system account " + account.accountKey() + " is positive.");
                }
                if ("SINK_ONLY".equals(account.systemPolicy()) && balance < 0L) {
                    balanceViolation("Sink system account " + account.accountKey() + " is negative.");
                }
            }
        }
        return accounts;
    }

    private void validateAccountIdentity(AccountProjection account) {
        if ("PLAYER".equals(account.kind())) {
            try {
                UUID playerId = MoneySql.uuid(account.playerUuid());
                if (!("player:" + playerId).equals(account.accountKey())
                        || account.systemCode() != null
                        || account.systemPolicy() != null) {
                    violation("Player Money account identity mismatch: " + account.accountId() + ".");
                }
            } catch (SQLException exception) {
                violation("Player Money account has a malformed UUID: " + account.accountId() + ".");
            }
        } else if (!"SYSTEM".equals(account.kind())) {
            violation("Money account has an unknown kind: " + account.accountId() + ".");
        }
        if (("ACTIVE".equals(account.state()) && account.blockedReason() != null)
                || ("BLOCKED".equals(account.state())
                && (account.blockedReason() == null || account.blockedReason().isBlank()))) {
            violation("Money account block state/reason mismatch: " + account.accountId() + ".");
        }
    }

    /**
     * Verifies the system-account set against the schema version actually present.
     *
     * <p>Accounts are required only from the schema version whose migration seeds them, so a
     * database — or a pre-migration backup — at an older version is never failed for lacking
     * an account it does not yet define.</p>
     */
    private void validateSystemAccounts(Map<Long, AccountProjection> accounts, int schemaVersion) {
        Map<String, AccountProjection> byCode = new HashMap<>();
        for (AccountProjection account : accounts.values()) {
            if (!"SYSTEM".equals(account.kind())) {
                continue;
            }
            if (byCode.put(account.systemCode(), account) != null) {
                violation("Duplicate Money system account code " + account.systemCode() + ".");
            }
        }
        int expected = MoneySystemAccount.countExpectedAt(schemaVersion);
        for (MoneySystemAccount required : MoneySystemAccount.values()) {
            if (!required.expectedAt(schemaVersion)) {
                continue;
            }
            AccountProjection account = byCode.get(required.id());
            if (account == null) {
                violation("Required Money system account is missing: " + required.id() + ".");
                continue;
            }
            if (!required.stableKey().equals(account.accountKey())
                    || !required.policy().name().equals(account.systemPolicy())
                    || account.playerUuid() != null
                    || !"ACTIVE".equals(account.state())) {
                violation("Money system account identity/policy mismatch: " + required.id() + ".");
            }
        }
        if (byCode.size() != expected) {
            violation("Unexpected Money system account is present.");
        }
    }

    private void validateAuditMetadata() throws SQLException {
        Map<String, String> values = new LinkedHashMap<>();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT metadata_key, metadata_value, updated_at_ms
                FROM money_audit_metadata
                ORDER BY metadata_key
                """);
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                if (result.getLong("updated_at_ms") != 0L
                        || values.put(
                        result.getString("metadata_key"),
                        result.getString("metadata_value")) != null) {
                    violation("Money audit metadata contains a duplicate or mutable row.");
                }
            }
        }
        String databaseId = values.get("database_id");
        if (values.size() != 3
                || databaseId == null
                || !databaseId.matches("[0-9a-f]{32}")
                || !"ShotzokCore:money".equals(values.get("currency_authority"))
                || !"0".equals(values.get("start_balance_cents"))) {
            violation("Money audit metadata identity/authority is invalid.");
        }
    }

    private long validateTransactions() throws SQLException {
        long count = 0L;
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT operation_id, payload_hash, payload_canonical, operation_type,
                       reason_code, state, result_code, failure_code, failure_detail,
                       expected_entry_count, metadata_count
                FROM money_transactions
                ORDER BY transaction_sequence
                """);
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                count++;
                byte[] operationBytes = result.getBytes("operation_id");
                UUID operationId;
                try {
                    operationId = MoneySql.uuid(operationBytes);
                } catch (SQLException exception) {
                    violation("Transaction with malformed operation ID was found.");
                    continue;
                }
                String state = result.getString("state");
                int expectedEntries = result.getInt("expected_entry_count");
                int expectedMetadata = result.getInt("metadata_count");
                List<LedgerPosting> postings;
                MoneyMetadata metadata;
                try {
                    postings = loadRequestPostings(operationBytes);
                    metadata = loadMetadata(operationBytes);
                } catch (IllegalArgumentException exception) {
                    violation("Transaction " + operationId + " has malformed immutable payload rows.");
                    continue;
                }
                if (postings.size() != expectedEntries) {
                    violation("Transaction " + operationId + " request-entry count mismatch.");
                }
                if (metadata.asMap().size() != expectedMetadata) {
                    violation("Transaction " + operationId + " metadata count mismatch.");
                }
                try {
                    MoneyTransactionRequest request = new MoneyTransactionRequest(
                            operationId,
                            MoneyOperationType.valueOf(result.getString("operation_type")),
                            MoneyTransactionReason.valueOf(result.getString("reason_code")),
                            postings,
                            metadata);
                    if ("POSTED".equals(state)
                            && !structuralValidator.validatePersisted(request).valid()) {
                        violation("Posted transaction has an invalid structural payload: "
                                + operationId + ".");
                    }
                    CanonicalMoneyRequest canonical = payloadCodec.canonicalize(request);
                    if (!Arrays.equals(canonical.payload(), result.getBytes("payload_canonical"))
                            || !Arrays.equals(canonical.hash(), result.getBytes("payload_hash"))) {
                        violation("Transaction " + operationId + " canonical payload/hash mismatch.");
                    }
                } catch (IllegalArgumentException exception) {
                    violation("Transaction " + operationId + " has an unknown operation type or reason.");
                }

                LedgerSummary summary = ledgerSummary(operationBytes);
                MoneyTransactionStatus storedResult = parseStoredResult(
                        operationId,
                        result.getString("result_code"));
                if ("BUILDING".equals(state)) {
                    violation("Incomplete BUILDING transaction persisted: " + operationId + ".");
                } else if ("POSTED".equals(state)) {
                    if (storedResult != MoneyTransactionStatus.APPLIED
                            || result.getString("failure_code") != null
                            || result.getString("failure_detail") != null
                            || summary.entryCount() != expectedEntries
                            || summary.distinctAccounts() != expectedEntries
                            || summary.sum().signum() != 0) {
                        violation("Posted transaction is incomplete or unbalanced: " + operationId + ".");
                    }
                } else if ("REJECTED".equals(state)) {
                    String failureCode = result.getString("failure_code");
                    if (summary.entryCount() != 0L
                            || !isDurableRejection(storedResult)
                            || failureCode == null
                            || failureCode.isBlank()
                            || !failureCode.equals(result.getString("failure_detail"))) {
                        violation("Rejected transaction has invalid terminal or ledger state: "
                                + operationId + ".");
                    }
                } else {
                    violation("Transaction " + operationId + " has an unknown state.");
                }
            }
        }
        return count;
    }

    private MoneyTransactionStatus parseStoredResult(UUID operationId, String resultCode) {
        try {
            return MoneyTransactionStatus.valueOf(resultCode);
        } catch (IllegalArgumentException | NullPointerException exception) {
            violation("Transaction " + operationId + " has an unknown stored result.");
            return null;
        }
    }

    private boolean isDurableRejection(MoneyTransactionStatus status) {
        return status == MoneyTransactionStatus.INSUFFICIENT_FUNDS
                || status == MoneyTransactionStatus.INVALID_AMOUNT
                || status == MoneyTransactionStatus.INVALID_REQUEST
                || status == MoneyTransactionStatus.ACCOUNT_BLOCKED
                || status == MoneyTransactionStatus.BALANCE_LIMIT_EXCEEDED
                || status == MoneyTransactionStatus.STALE_BALANCE;
    }

    private List<LedgerPosting> loadRequestPostings(byte[] operationId) throws SQLException {
        List<LedgerPosting> postings = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT ordinal, account_key, kind, player_uuid, system_code, direction, amount_cents
                FROM money_transaction_requests
                WHERE operation_id = ?
                ORDER BY ordinal
                """)) {
            statement.setBytes(1, operationId);
            try (ResultSet result = statement.executeQuery()) {
                int expectedOrdinal = 0;
                while (result.next()) {
                    if (result.getInt("ordinal") != expectedOrdinal++) {
                        throw new SQLException("Money request posting ordinals are not contiguous.");
                    }
                    MoneyAccountRef account;
                    if ("PLAYER".equals(result.getString("kind"))) {
                        account = new PlayerMoneyAccount(MoneySql.uuid(result.getBytes("player_uuid")));
                    } else if ("SYSTEM".equals(result.getString("kind"))) {
                        String systemCode = result.getString("system_code");
                        account = Arrays.stream(MoneySystemAccount.values())
                                .filter(system -> system.id().equals(systemCode))
                                .findFirst()
                                .orElseThrow(() -> new SQLException(
                                        "Unknown Money system account in request payload."));
                    } else {
                        throw new SQLException("Unknown Money account kind in request payload.");
                    }
                    if (!account.stableKey().equals(result.getString("account_key"))) {
                        throw new SQLException("Money request account key does not match its identity.");
                    }
                    postings.add(new LedgerPosting(
                            account,
                            LedgerDirection.valueOf(result.getString("direction")),
                            MoneyAmount.ofCents(result.getLong("amount_cents"))));
                }
            }
        }
        return postings;
    }

    private MoneyMetadata loadMetadata(byte[] operationId) throws SQLException {
        Map<String, String> metadata = new LinkedHashMap<>();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT metadata_key, metadata_value
                FROM money_transaction_metadata
                WHERE operation_id = ?
                ORDER BY metadata_key
                """)) {
            statement.setBytes(1, operationId);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    if (metadata.put(
                            result.getString("metadata_key"),
                            result.getString("metadata_value")) != null) {
                        throw new SQLException("Duplicate Money metadata key.");
                    }
                }
            }
        }
        return MoneyMetadata.of(metadata);
    }

    private LedgerSummary ledgerSummary(byte[] operationId) throws SQLException {
        long count = 0L;
        Set<Long> accountIds = new HashSet<>();
        BigInteger sum = BigInteger.ZERO;
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT account_id, delta_cents
                FROM money_ledger_entries
                WHERE operation_id = ?
                ORDER BY ordinal
                """)) {
            statement.setBytes(1, operationId);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    count++;
                    accountIds.add(result.getLong("account_id"));
                    sum = sum.add(BigInteger.valueOf(result.getLong("delta_cents")));
                }
            }
        }
        return new LedgerSummary(count, accountIds.size(), sum);
    }

    private long validateLedgerAndProjections(
            Map<Long, AccountProjection> accounts
    ) throws SQLException {
        Map<Long, DerivedProjection> derived = new HashMap<>();
        accounts.values().forEach(account -> derived.put(
                account.accountId(),
                new DerivedProjection(
                        BigInteger.ZERO,
                        BigInteger.ZERO,
                        null,
                        account.createdAtMillis())));
        BigInteger globalLedgerTotal = BigInteger.ZERO;
        long entryCount = 0L;

        // Replay in insertion order. The ledger is append-only and written by one connection,
        // so rowid order is the order balances were actually applied. Transaction sequence is
        // not: before bank tax was settled ahead of the outer header, a tax posting collected
        // inside another transaction got the later sequence but wrote its entries first.

        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT entry.operation_id, entry.ordinal, entry.account_id,
                       entry.delta_cents, entry.balance_after_cents,
                       transaction_header.created_at_ms,
                       account.account_key,
                       request.account_key AS request_account_key,
                       request.direction AS request_direction,
                       request.amount_cents AS request_amount_cents
                FROM money_ledger_entries entry
                JOIN money_transactions transaction_header
                    ON transaction_header.operation_id = entry.operation_id
                JOIN money_accounts account
                    ON account.account_id = entry.account_id
                LEFT JOIN money_transaction_requests request
                    ON request.operation_id = entry.operation_id
                   AND request.ordinal = entry.ordinal
                ORDER BY entry.rowid
                """);
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                entryCount++;
                long accountId = result.getLong("account_id");
                AccountProjection account = accounts.get(accountId);
                if (account == null) {
                    violation("Ledger entry references unknown account " + accountId + ".");
                    continue;
                }
                String requestAccountKey = result.getString("request_account_key");
                String requestDirection = result.getString("request_direction");
                Object requestAmount = result.getObject("request_amount_cents");
                if (requestAccountKey == null
                        || !account.accountKey().equals(requestAccountKey)
                        || requestAmount == null) {
                    violation("Ledger entry does not match its immutable request account.");
                } else {
                    long amount = result.getLong("request_amount_cents");
                    long expectedDelta;
                    if ("CREDIT".equals(requestDirection)) {
                        expectedDelta = amount;
                    } else if ("DEBIT".equals(requestDirection)) {
                        expectedDelta = -amount;
                    } else {
                        expectedDelta = 0L;
                    }
                    if (amount <= 0L
                            || amount > MoneyAmount.HARD_MAX_CENTS
                            || result.getLong("delta_cents") != expectedDelta) {
                        violation("Ledger entry amount/direction differs from its immutable request.");
                    }
                }
                DerivedProjection previous = derived.get(accountId);
                BigInteger next = previous.balance()
                        .add(BigInteger.valueOf(result.getLong("delta_cents")));
                derived.put(
                        accountId,
                        new DerivedProjection(
                                next,
                                previous.revision().add(BigInteger.ONE),
                                result.getBytes("operation_id"),
                                result.getLong("created_at_ms")));
                globalLedgerTotal = globalLedgerTotal.add(
                        BigInteger.valueOf(result.getLong("delta_cents")));
                if (!next.equals(BigInteger.valueOf(result.getLong("balance_after_cents")))) {
                    balanceViolation("Ledger balance-after mismatch for account " + account.accountKey() + ".");
                }
                if ("PLAYER".equals(account.kind()) && next.signum() < 0) {
                    balanceViolation("Ledger history makes player account "
                            + account.accountKey() + " negative.");
                }
            }
        }

        if (globalLedgerTotal.signum() != 0) {
            violation("Global Money ledger does not sum to zero.");
        }
        for (AccountProjection account : accounts.values()) {
            DerivedProjection ledgerProjection = derived.getOrDefault(
                    account.accountId(),
                    new DerivedProjection(
                            BigInteger.ZERO,
                            BigInteger.ZERO,
                            null,
                            account.createdAtMillis()));
            if (!ledgerProjection.balance().equals(BigInteger.valueOf(account.balanceCents()))) {
                balanceViolation("Projection differs from ledger for account "
                        + account.accountKey() + ".");
            }
            if (!ledgerProjection.revision().equals(BigInteger.valueOf(account.revision()))
                    || !Arrays.equals(
                    ledgerProjection.lastOperationId(),
                    account.lastOperationId())
                    || ledgerProjection.updatedAtMillis() != account.updatedAtMillis()) {
                balanceViolation("Projection lineage differs from ledger for account "
                        + account.accountKey() + ".");
            }
        }
        return entryCount;
    }

    private void validateTransactionAttempts() throws SQLException {
        byte[] currentOperation = null;
        UUID currentOperationId = null;
        int initialAttemptCount = 0;
        boolean sawAttempt = false;

        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT transaction_header.operation_id,
                       transaction_header.payload_hash AS transaction_payload_hash,
                       transaction_header.result_code AS transaction_result_code,
                       transaction_header.failure_code AS transaction_failure_code,
                       attempt.attempt_sequence,
                       attempt.payload_hash AS attempt_payload_hash,
                       attempt.result_code AS attempt_result_code,
                       attempt.matched_existing,
                       attempt.failure_code AS attempt_failure_code
                FROM money_transactions transaction_header
                LEFT JOIN money_transaction_attempts attempt
                    ON attempt.operation_id = transaction_header.operation_id
                ORDER BY transaction_header.transaction_sequence, attempt.attempt_sequence
                """);
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                byte[] operation = result.getBytes("operation_id");
                if (!Arrays.equals(currentOperation, operation)) {
                    validateCompletedAttemptGroup(
                            currentOperationId,
                            sawAttempt,
                            initialAttemptCount);
                    currentOperation = operation;
                    currentOperationId = safeOperationId(operation);
                    initialAttemptCount = 0;
                    sawAttempt = false;
                }
                if (result.getObject("attempt_sequence") == null) {
                    continue;
                }

                boolean firstAttempt = !sawAttempt;
                sawAttempt = true;
                byte[] transactionHash = result.getBytes("transaction_payload_hash");
                byte[] attemptHash = result.getBytes("attempt_payload_hash");
                boolean samePayloadHash = Arrays.equals(transactionHash, attemptHash);
                boolean matchedExisting = result.getInt("matched_existing") == 1;
                MoneyTransactionStatus transactionResult = parseAttemptStatus(
                        currentOperationId,
                        result.getString("transaction_result_code"),
                        "transaction");
                MoneyTransactionStatus attemptResult = parseAttemptStatus(
                        currentOperationId,
                        result.getString("attempt_result_code"),
                        "attempt");
                String transactionFailure = result.getString("transaction_failure_code");
                String attemptFailure = result.getString("attempt_failure_code");

                if (samePayloadHash && !matchedExisting) {
                    initialAttemptCount++;
                }
                if (firstAttempt && (!samePayloadHash || matchedExisting)) {
                    violation("Transaction " + currentOperationId
                            + " does not begin with its canonical initial attempt.");
                }

                if (!samePayloadHash) {
                    if (matchedExisting
                            || attemptResult != MoneyTransactionStatus.CONFLICTING_IDEMPOTENCY_KEY
                            || !"IDEMPOTENCY_PAYLOAD_CONFLICT".equals(attemptFailure)) {
                        violation("Transaction " + currentOperationId
                                + " has invalid conflicting-idempotency attempt history.");
                    }
                    continue;
                }

                MoneyTransactionStatus expectedResult =
                        matchedExisting && transactionResult == MoneyTransactionStatus.APPLIED
                                ? MoneyTransactionStatus.ALREADY_APPLIED
                                : transactionResult;
                if (attemptResult != expectedResult
                        || !Objects.equals(transactionFailure, attemptFailure)) {
                    violation("Transaction " + currentOperationId
                            + " has attempt history inconsistent with its terminal result.");
                }
            }
        }
        validateCompletedAttemptGroup(currentOperationId, sawAttempt, initialAttemptCount);
    }

    private UUID safeOperationId(byte[] operation) {
        try {
            return MoneySql.uuid(operation);
        } catch (SQLException exception) {
            return new UUID(0L, 0L);
        }
    }

    private MoneyTransactionStatus parseAttemptStatus(
            UUID operationId,
            String resultCode,
            String source
    ) {
        try {
            return MoneyTransactionStatus.valueOf(resultCode);
        } catch (IllegalArgumentException | NullPointerException exception) {
            violation("Transaction " + operationId + " has an unknown " + source
                    + " result in its attempt history.");
            return null;
        }
    }

    private void validateCompletedAttemptGroup(
            UUID operationId,
            boolean sawAttempt,
            int initialAttemptCount
    ) {
        if (operationId == null) {
            return;
        }
        if (!sawAttempt) {
            violation("Transaction " + operationId + " has no audit attempt.");
        } else if (initialAttemptCount != 1) {
            violation("Transaction " + operationId
                    + " does not have exactly one canonical initial attempt.");
        }
    }

    private void validateIntegrityHistory(
            long currentAccountCount,
            long currentTransactionCount,
            long currentLedgerEntryCount
    ) throws SQLException {
        long previousAccountCount = -1L;
        long previousTransactionCount = -1L;
        long previousLedgerEntryCount = -1L;
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT check_sequence, check_type, status, account_count,
                       transaction_count, ledger_entry_count, mismatch_count, summary
                FROM money_integrity_history
                ORDER BY check_sequence
                """);
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                long sequence = result.getLong("check_sequence");
                long accountCount = result.getLong("account_count");
                long transactionCount = result.getLong("transaction_count");
                long ledgerEntryCount = result.getLong("ledger_entry_count");
                boolean validIdentity = "STARTUP".equals(result.getString("check_type"))
                        || "RECONCILIATION".equals(result.getString("check_type"));
                if (!validIdentity
                        || !"HEALTHY".equals(result.getString("status"))
                        || result.getLong("mismatch_count") != 0L
                        || !"ok".equals(result.getString("summary"))) {
                    violation("Integrity history row " + sequence
                            + " is not a valid successful check.");
                }
                // A history row records the counts as they stood when it was written, which
                // may predate a migration that introduced another system account. Holding an
                // old row to today's account set would fail every upgraded database, so the
                // floor is the accounts that have existed since schema version 1.
                if (accountCount < MoneySystemAccount.baselineCount()
                        || accountCount < previousAccountCount
                        || transactionCount < previousTransactionCount
                        || ledgerEntryCount < previousLedgerEntryCount
                        || accountCount > currentAccountCount
                        || transactionCount > currentTransactionCount
                        || ledgerEntryCount > currentLedgerEntryCount) {
                    violation("Integrity history row " + sequence
                            + " has impossible append-only counters.");
                }
                previousAccountCount = accountCount;
                previousTransactionCount = transactionCount;
                previousLedgerEntryCount = ledgerEntryCount;
            }
        }
    }

    private void validateGlobalProjectionTotal(Map<Long, AccountProjection> accounts) {
        BigInteger total = accounts.values().stream()
                .map(account -> BigInteger.valueOf(account.balanceCents()))
                .reduce(BigInteger.ZERO, BigInteger::add);
        if (total.signum() != 0) {
            violation("Global Money balance projection does not sum to zero.");
        }
    }

    private void validateSellState() throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT sale_id, receipt_id, event_id, money_operation_id, player_uuid,
                       request_sha256, item_manifest_sha256, price_catalog_sha256,
                       item_count, total_quantity, total_cents, state, revision,
                       created_at_ms
                FROM sell_sagas
                ORDER BY sale_sequence
                """);
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                UUID saleId;
                UUID receiptId;
                UUID eventId;
                UUID playerId;
                try {
                    saleId = MoneySql.uuid(result.getBytes("sale_id"));
                    receiptId = MoneySql.uuid(result.getBytes("receipt_id"));
                    eventId = MoneySql.uuid(result.getBytes("event_id"));
                    playerId = MoneySql.uuid(result.getBytes("player_uuid"));
                    if (!saleId.equals(MoneySql.uuid(result.getBytes("money_operation_id")))) {
                        violation("Sell " + saleId + " does not reuse its ID for Money settlement.");
                    }
                } catch (SQLException exception) {
                    violation("Sell saga has a malformed immutable UUID.");
                    continue;
                }

                List<SellPreparedItem> items;
                SellSagaState state;
                try {
                    items = loadSellItems(saleId);
                    state = SellSagaState.valueOf(result.getString("state"));
                } catch (IllegalArgumentException | ArithmeticException exception) {
                    violation("Sell " + saleId + " has invalid item or state data.");
                    continue;
                }
                long quantity = 0L;
                long total = 0L;
                for (SellPreparedItem item : items) {
                    quantity = Math.addExact(quantity, item.quantity());
                    total = Math.addExact(total, item.lineTotal().cents());
                }
                byte[] storedManifest = result.getBytes("item_manifest_sha256");
                if (items.size() != result.getInt("item_count")
                        || quantity != result.getLong("total_quantity")
                        || total != result.getLong("total_cents")
                        || !Arrays.equals(
                        storedManifest,
                        SellPayloadCodec.itemManifest(items))) {
                    violation("Sell " + saleId + " item manifest/count/totals mismatch.");
                }

                SellPreparedSale prepared;
                SellSagaSnapshot snapshot;
                try {
                    prepared = new SellPreparedSale(
                            saleId,
                            receiptId,
                            eventId,
                            playerId,
                            result.getString("price_catalog_sha256"),
                            items);
                    snapshot = new SellSagaSnapshot(
                            saleId,
                            receiptId,
                            eventId,
                            playerId,
                            state,
                            result.getInt("revision"),
                            result.getString("price_catalog_sha256"),
                            result.getBytes("request_sha256"),
                            storedManifest,
                            MoneyAmount.ofCents(total),
                            items,
                            Instant.ofEpochMilli(result.getLong("created_at_ms")),
                            "");
                } catch (IllegalArgumentException exception) {
                    violation("Sell " + saleId + " immutable request cannot be reconstructed.");
                    continue;
                }
                if (!Arrays.equals(prepared.requestSha256(), result.getBytes("request_sha256"))) {
                    violation("Sell " + saleId + " immutable request hash mismatch.");
                }
                validateSellTransitions(snapshot);
                validateSellAttempts(snapshot);
                validateSellTerminalProof(snapshot);
            }
        } catch (ArithmeticException exception) {
            violation("Sell aggregate arithmetic overflow was detected.");
        }
    }

    private void validateNativeSellState() throws SQLException {
        boolean chestSources = MoneySql.queryInt(connection, "PRAGMA user_version") >= 9;
        if (chestSources) {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT source_bytes, source_sha256 FROM sell_chest_sources");
                 ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    if (!MessageDigest.isEqual(SellPayloadCodec.sha256(rows.getBytes(1)), rows.getBytes(2))) {
                        violation("Chest sell source checksum mismatch.");
                    }
                }
            }
        }
        if (MoneySql.queryInt(connection, """
                SELECT COUNT(*) FROM sell_escrow_items item
                WHERE item.source_slot IS NULL AND NOT EXISTS (
                    SELECT 1 FROM sell_native_sessions native
                    JOIN sell_sagas saga ON saga.sale_id = native.sale_id
                    WHERE native.sale_id = item.sale_id
                      AND native.player_uuid = saga.player_uuid
                )
                """ + (chestSources ? " AND NOT EXISTS (SELECT 1 FROM sell_chest_sources chest WHERE chest.sale_id = item.sale_id)" : "")) != 0) {
            violation("Native sell escrow lacks its durable session link.");
        }
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT session_id, player_uuid, state, revision,
                    baseline_bytes, baseline_sha256,
                    post_inventory_bytes, post_inventory_sha256,
                    sale_id, failure_code
                FROM sell_native_sessions
                ORDER BY session_sequence
                """);
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                UUID sessionId;
                UUID playerId;
                try {
                    sessionId = MoneySql.uuid(result.getBytes("session_id"));
                    playerId = MoneySql.uuid(result.getBytes("player_uuid"));
                } catch (RuntimeException exception) {
                    violation("Native sell session has malformed UUID identity.");
                    continue;
                }
                byte[] baseline = result.getBytes("baseline_bytes");
                byte[] baselineHash = result.getBytes("baseline_sha256");
                if (baseline == null || baselineHash == null
                        || !MessageDigest.isEqual(
                        baselineHash, SellPayloadCodec.sha256(baseline))) {
                    violation("Native sell " + sessionId + " baseline hash mismatch.");
                } else {
                    try {
                        SellInventorySnapshot.decode(baseline);
                    } catch (RuntimeException exception) {
                        violation("Native sell " + sessionId + " baseline is not canonical.");
                    }
                }
                byte[] post = result.getBytes("post_inventory_bytes");
                byte[] postHash = result.getBytes("post_inventory_sha256");
                byte[] saleBytes = result.getBytes("sale_id");
                boolean linked = saleBytes != null;
                if (linked != (post != null) || linked != (postHash != null)) {
                    violation("Native sell " + sessionId + " linkage is incomplete.");
                    continue;
                }
                if (post != null) {
                    if (!MessageDigest.isEqual(postHash, SellPayloadCodec.sha256(post))) {
                        violation("Native sell " + sessionId + " post-inventory hash mismatch.");
                    } else {
                        try {
                            SellInventorySnapshot.decode(post);
                        } catch (RuntimeException exception) {
                            violation("Native sell " + sessionId
                                    + " post-inventory is not canonical.");
                        }
                    }
                }
                String state = result.getString("state");
                int revision = result.getInt("revision");
                if ((state.equals("OPEN") && (revision != 0 || linked))
                        || (state.equals("PREPARED") && (revision != 1 || !linked))
                        || ((state.equals("FINISHED") || state.equals("RESTORED")
                        || state.equals("MANUAL_HOLD")) && revision != 1 && revision != 2)) {
                    violation("Native sell " + sessionId + " state/revision mismatch.");
                }
                if (linked) {
                    UUID saleId = MoneySql.uuid(saleBytes);
                    try (PreparedStatement saleStatement = connection.prepareStatement(
                            "SELECT player_uuid FROM sell_sagas WHERE sale_id = ?")) {
                        saleStatement.setBytes(1, MoneySql.uuidBytes(saleId));
                        try (ResultSet sale = saleStatement.executeQuery()) {
                            if (!sale.next()
                                    || !playerId.equals(MoneySql.uuid(
                                    sale.getBytes("player_uuid")))
                                    || sale.next()) {
                                violation("Native sell " + sessionId
                                        + " sale/player linkage mismatch.");
                            }
                        }
                    }
                }
            }
        }
    }

    private List<SellPreparedItem> loadSellItems(UUID saleId) throws SQLException {
        List<SellPreparedItem> items = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT ordinal, display_slot, source_slot, material_key, quantity,
                       item_bytes, item_sha256, unit_price_cents, line_total_cents
                FROM sell_escrow_items
                WHERE sale_id = ?
                ORDER BY ordinal
                """)) {
            statement.setBytes(1, MoneySql.uuidBytes(saleId));
            try (ResultSet result = statement.executeQuery()) {
                int expectedOrdinal = 0;
                while (result.next()) {
                    byte[] itemBytes = result.getBytes("item_bytes");
                    byte[] storedHash = result.getBytes("item_sha256");
                    if (!Arrays.equals(storedHash, SellPayloadCodec.sha256(itemBytes))) {
                        violation("Sell " + saleId + " escrow item hash mismatch.");
                    }
                    org.bukkit.Material material = org.bukkit.Material.matchMaterial(
                            result.getString("material_key"));
                    if (material == null) {
                        throw new IllegalArgumentException("Unknown stored sell Material.");
                    }
                    int ordinal = result.getInt("ordinal");
                    if (ordinal != expectedOrdinal++) {
                        violation("Sell " + saleId + " escrow ordinals are not contiguous.");
                    }
                    items.add(new SellPreparedItem(
                            ordinal,
                            result.getInt("display_slot"),
                            MoneySql.sellSourceSlot(result),
                            material,
                            result.getInt("quantity"),
                            itemBytes,
                            storedHash,
                            MoneyAmount.ofCents(result.getLong("unit_price_cents")),
                            MoneyAmount.ofCents(result.getLong("line_total_cents"))));
                }
            }
        }
        return List.copyOf(items);
    }

    private void validateSellTransitions(SellSagaSnapshot saga) throws SQLException {
        int expectedRevision = 0;
        SellSagaState previous = null;
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT revision, from_state, to_state, cause_code, proof_sha256,
                       happened_at_ms
                FROM sell_saga_transitions
                WHERE sale_id = ?
                ORDER BY revision
                """)) {
            statement.setBytes(1, MoneySql.uuidBytes(saga.saleId()));
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    int revision = result.getInt("revision");
                    SellSagaState to;
                    try {
                        to = SellSagaState.valueOf(result.getString("to_state"));
                    } catch (IllegalArgumentException exception) {
                        violation("Sell " + saga.saleId() + " has an unknown transition state.");
                        return;
                    }
                    String fromRaw = result.getString("from_state");
                    byte[] proof = result.getBytes("proof_sha256");
                    if (revision != expectedRevision
                            || (revision == 0
                            && (fromRaw != null || to != SellSagaState.PREPARED))
                            || (revision > 0
                            && (previous == null
                            || !previous.name().equals(fromRaw)
                            || !previous.canTransitionTo(to)))
                            || result.getString("cause_code") == null
                            || result.getLong("happened_at_ms") < 0L) {
                        violation("Sell " + saga.saleId() + " transition history is invalid.");
                    }
                    if ((previous == SellSagaState.PREPARED
                            && to == SellSagaState.ESCROWED)
                            || (previous == SellSagaState.RETURN_PENDING
                            && to == SellSagaState.RETURNED)) {
                        byte[] expectedProof = SellPayloadCodec.recoveryProof(
                                saga.saleId(),
                                saga.itemManifestSha256(),
                                to.name());
                        if (proof == null || !Arrays.equals(proof, expectedProof)) {
                            violation("Sell " + saga.saleId()
                                    + " has an invalid playerdata barrier proof.");
                        }
                    }
                    previous = to;
                    expectedRevision++;
                }
            }
        }
        if (expectedRevision != saga.revision() + 1 || previous != saga.state()) {
            violation("Sell " + saga.saleId() + " revision/current-state mismatch.");
        }
    }

    private void validateSellAttempts(SellSagaSnapshot saga) throws SQLException {
        int initial = 0;
        boolean first = true;
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT request_sha256, result_code, matched_existing, failure_code
                FROM sell_saga_attempts
                WHERE sale_id = ?
                ORDER BY attempt_sequence
                """)) {
            statement.setBytes(1, MoneySql.uuidBytes(saga.saleId()));
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    boolean same = Arrays.equals(
                            saga.requestSha256(),
                            result.getBytes("request_sha256"));
                    boolean matched = result.getInt("matched_existing") == 1;
                    String status = result.getString("result_code");
                    String failure = result.getString("failure_code");
                    if (first && (!same || matched || !"APPLIED".equals(status))) {
                        violation("Sell " + saga.saleId()
                                + " does not begin with its canonical prepare attempt.");
                    }
                    first = false;
                    if (same && !matched && "APPLIED".equals(status)) {
                        initial++;
                    } else if (same
                            && (!matched || !"ALREADY_APPLIED".equals(status))) {
                        violation("Sell " + saga.saleId() + " has invalid replay attempt data.");
                    } else if (!same
                            && (matched
                            || !"CONFLICTING_IDEMPOTENCY_KEY".equals(status)
                            || !"CONFLICTING_IDEMPOTENCY_KEY".equals(failure))) {
                        violation("Sell " + saga.saleId() + " has invalid conflict attempt data.");
                    }
                }
            }
        }
        if (first || initial != 1) {
            violation("Sell " + saga.saleId() + " lacks one canonical initial attempt.");
        }
    }

    private void validateSellTerminalProof(SellSagaSnapshot saga) throws SQLException {
        int receipts = 0;
        int outbox = 0;
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT receipt.receipt_id, receipt.player_uuid, receipt.total_cents,
                       receipt.price_catalog_sha256, receipt.receipt_canonical,
                       receipt.receipt_sha256, receipt.completed_at_ms,
                       receipt.money_operation_id,
                       outbox.event_id, outbox.player_uuid AS outbox_player_uuid,
                       outbox.payload_canonical, outbox.payload_sha256,
                       transaction_record.state AS money_state,
                       transaction_record.result_code AS money_result,
                       transaction_record.decided_at_ms AS money_decided_at_ms
                FROM sell_receipts receipt
                LEFT JOIN sell_outbox outbox ON outbox.receipt_id = receipt.receipt_id
                JOIN money_transactions transaction_record
                  ON transaction_record.operation_id = receipt.money_operation_id
                WHERE receipt.sale_id = ?
                """)) {
            statement.setBytes(1, MoneySql.uuidBytes(saga.saleId()));
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    receipts++;
                    if (result.getBytes("event_id") != null) {
                        outbox++;
                    }
                    long completedAt = result.getLong("completed_at_ms");
                    byte[] expectedCanonical =
                            SellPayloadCodec.receiptCanonical(saga, completedAt);
                    byte[] canonical = result.getBytes("receipt_canonical");
                    byte[] hash = result.getBytes("receipt_sha256");
                    byte[] eventId = result.getBytes("event_id");
                    byte[] outboxPlayerId = result.getBytes("outbox_player_uuid");
                    if (!saga.receiptId().equals(MoneySql.uuid(result.getBytes("receipt_id")))
                            || !saga.saleId().equals(MoneySql.uuid(
                            result.getBytes("money_operation_id")))
                            || eventId == null
                            || !saga.eventId().equals(MoneySql.uuid(eventId))
                            || !saga.playerId().equals(MoneySql.uuid(result.getBytes("player_uuid")))
                            || outboxPlayerId == null
                            || !saga.playerId().equals(MoneySql.uuid(outboxPlayerId))
                            || saga.total().cents() != result.getLong("total_cents")
                            || completedAt != result.getLong("money_decided_at_ms")
                            || !saga.priceCatalogFingerprint().equals(
                            result.getString("price_catalog_sha256"))
                            || !Arrays.equals(canonical, expectedCanonical)
                            || !Arrays.equals(hash, SellPayloadCodec.sha256(canonical))
                            || !Arrays.equals(canonical, result.getBytes("payload_canonical"))
                            || !Arrays.equals(hash, result.getBytes("payload_sha256"))
                            || !"POSTED".equals(result.getString("money_state"))
                            || !"APPLIED".equals(result.getString("money_result"))) {
                        violation("Sell " + saga.saleId()
                                + " receipt/outbox/Money proof mismatch.");
                    }
                }
            }
        }
        if (saga.state() == SellSagaState.COMPLETED) {
            if (receipts != 1 || outbox != 1) {
                violation("Completed sell " + saga.saleId()
                        + " lacks exactly one receipt and outbox event.");
            }
        } else if (receipts != 0 || outbox != 0) {
            violation("Non-completed sell " + saga.saleId()
                    + " unexpectedly has a receipt/outbox event.");
        }

        String moneyState = null;
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT state FROM money_transactions WHERE operation_id = ?")) {
            statement.setBytes(1, MoneySql.uuidBytes(saga.saleId()));
            try (ResultSet result = statement.executeQuery()) {
                if (result.next()) {
                    moneyState = result.getString(1);
                    if (result.next()) {
                        violation("Sell " + saga.saleId() + " has ambiguous Money state.");
                    }
                }
            }
        }
        if ((saga.state() == SellSagaState.COMPLETED && !"POSTED".equals(moneyState))
                || ((saga.state() == SellSagaState.RETURN_PENDING
                || saga.state() == SellSagaState.RETURNED)
                && !"REJECTED".equals(moneyState))
                || ((saga.state() == SellSagaState.PREPARED
                || saga.state() == SellSagaState.ESCROWED
                || saga.state() == SellSagaState.CANCELLED)
                && moneyState != null)) {
            violation("Sell " + saga.saleId() + " state is split from its Money outcome.");
        }
    }

    /**
     * Proves the bounty escrow invariant: the sum of active bounty aggregates, the sum of
     * unsettled contributions, and the authoritative bounty escrow projection must all be
     * exactly equal, and no aggregate may drift from the contributions funding it.
     */
    private void validateBountyState() throws SQLException {
        BigInteger liabilities = bountySum(
                "SELECT COALESCE(SUM(total_cents), 0) FROM bounty_aggregates");
        BigInteger backing = bountySum(
                "SELECT COALESCE(SUM(amount_cents), 0) FROM bounty_contributions WHERE state = 'ACTIVE'");
        BigInteger escrow = bountySum(
                """
                SELECT COALESCE(projection.balance_cents, 0)
                FROM money_accounts account
                JOIN money_balance_projection projection
                  ON projection.account_id = account.account_id
                WHERE account.kind = 'SYSTEM' AND account.system_code = 'bounty_escrow'
                """);

        if (escrow.signum() < 0) {
            balanceViolation("Bounty escrow backing is negative: " + escrow + ".");
        }
        if (!liabilities.equals(escrow)) {
            balanceViolation("Active bounty liabilities " + liabilities
                    + " do not equal bounty escrow backing " + escrow + ".");
        }
        if (!backing.equals(escrow)) {
            balanceViolation("Unsettled bounty contributions " + backing
                    + " do not equal bounty escrow backing " + escrow + ".");
        }

        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT aggregate.target_uuid AS target_uuid,
                       aggregate.total_cents AS total_cents,
                       COALESCE((
                           SELECT SUM(contribution.amount_cents)
                           FROM bounty_contributions contribution
                           WHERE contribution.target_uuid = aggregate.target_uuid
                             AND contribution.state = 'ACTIVE'
                       ), 0) AS active_cents
                FROM bounty_aggregates aggregate
                """);
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                long total = result.getLong("total_cents");
                long active = result.getLong("active_cents");
                if (total != active) {
                    balanceViolation("Bounty aggregate for "
                            + MoneySql.uuid(result.getBytes("target_uuid"))
                            + " holds " + total
                            + " but its active contributions total " + active + ".");
                }
            }
        }

        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT COUNT(*)
                FROM bounty_payouts payout
                WHERE payout.amount_cents <> (
                    SELECT COALESCE(SUM(contribution.amount_cents), 0)
                    FROM bounty_contributions contribution
                    WHERE contribution.settled_payout_id = payout.payout_id
                )
                """);
             ResultSet result = statement.executeQuery()) {
            long mismatched = result.next() ? result.getLong(1) : 0L;
            if (mismatched > 0L) {
                balanceViolation(mismatched
                        + " bounty payouts do not equal the contributions they settled.");
            }
        }
    }

    private BigInteger bountySum(String sql) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet result = statement.executeQuery()) {
            return result.next() ? BigInteger.valueOf(result.getLong(1)) : BigInteger.ZERO;
        }
    }

    private void balanceViolation(String message) {
        balanceMismatchCount++;
        violation(message);
    }

    private void violation(String message) {
        if (violations.size() < MAXIMUM_REPORTED_VIOLATIONS) {
            violations.add(message);
        } else {
            violationsTruncated = true;
        }
    }

    private record AccountProjection(
            long accountId,
            String accountKey,
            String kind,
            byte[] playerUuid,
            String systemCode,
            String systemPolicy,
            String state,
            String blockedReason,
            long createdAtMillis,
            long balanceCents,
            long revision,
            byte[] lastOperationId,
            long updatedAtMillis
    ) {
    }

    private record DerivedProjection(
            BigInteger balance,
            BigInteger revision,
            byte[] lastOperationId,
            long updatedAtMillis
    ) {
    }

    private record LedgerSummary(
            long entryCount,
            long distinctAccounts,
            BigInteger sum
    ) {
    }
}
