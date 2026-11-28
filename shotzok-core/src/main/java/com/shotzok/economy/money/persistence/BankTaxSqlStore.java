package com.shotzok.economy.money.persistence;

import com.shotzok.economy.bank.BankSnapshot;
import com.shotzok.economy.bank.BankTaxAccrual;
import com.shotzok.economy.money.*;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.IntSupplier;

/** Runs only inside the owning Money transaction and on its serialized worker. */
final class BankTaxSqlStore {
    private final Connection connection;
    private final PostingPort port;
    private final long maximumTransaction;
    private final IntSupplier periodDays;
    private boolean collecting;

    BankTaxSqlStore(Connection connection, PostingPort port, long maximumTransaction) {
        this(connection, port, maximumTransaction, () -> 1);
    }

    /**
     * @param periodDays the configured collection period in whole UTC days, read on every
     *     settlement so a reload applies to the next boundary. It is not persisted: changing it
     *     moves the collection boundaries and the per-collection charge (daily rate times days).
     */
    BankTaxSqlStore(Connection connection, PostingPort port, long maximumTransaction, IntSupplier periodDays) {
        this.connection = connection;
        this.port = port;
        this.maximumTransaction = maximumTransaction;
        this.periodDays = periodDays;
    }

    boolean collecting() { return collecting; }

    /**
     * Schedules {@code basisPoints} from the next UTC midnight (or from now for the very first
     * policy). A rate that is scheduled but not yet effective has accrued nothing, so a newer
     * configuration replaces it in this transaction instead of being refused: changing 5% to
     * 3% and back to 5% on the same day simply cancels the pending 3%. Effective policies
     * stay immutable; the schema trigger enforces the same rule.
     *
     * @return false only when a pending policy cannot be replaced safely (for example after a
     *     wall-clock rollback left accruals at or beyond it)
     */
    boolean configure(int basisPoints, long now) throws SQLException {
        if (basisPoints < 0 || basisPoints > 10_000) throw new IllegalArgumentException("Invalid tax rate");
        List<Policy> policies = policies();
        if (policies.isEmpty()) {
            insertPolicy(now, basisPoints);
            return true;
        }
        Policy last = policies.getLast();
        if (last.rate() == basisPoints) return true;
        long effective = Math.addExact(now - now % BankTaxAccrual.DAY_MILLIS, BankTaxAccrual.DAY_MILLIS);
        if (last.at() > now) {
            if (policies.size() < 2) return false;
            Policy current = policies.get(policies.size() - 2);
            if (current.at() > now || last.at() <= maxAccruedAt()) return false;
            try (var statement = connection.prepareStatement(
                    "DELETE FROM bank_tax_policies WHERE effective_at_ms = ?")) {
                statement.setLong(1, last.at());
                if (statement.executeUpdate() != 1) throw new SQLException("Pending bank tax policy vanished");
            }
            if (current.rate() != basisPoints) insertPolicy(effective, basisPoints);
            return true;
        }
        if (last.at() >= effective) return false;
        insertPolicy(effective, basisPoints);
        return true;
    }

    private void insertPolicy(long effective, int basisPoints) throws SQLException {
        try (var statement = connection.prepareStatement(
                "INSERT INTO bank_tax_policies(effective_at_ms, daily_basis_points) VALUES (?, ?)")) {
            statement.setLong(1, effective);
            statement.setInt(2, basisPoints);
            statement.executeUpdate();
        }
    }

    private long maxAccruedAt() throws SQLException {
        try (var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT COALESCE(MAX(accrued_at_ms), -1) FROM bank_tax_accounts")) {
            return rows.next() ? rows.getLong(1) : -1;
        }
    }

    BankSnapshot touch(UUID player, long now) throws SQLException {
        long balance;
        long createdAt;
        try (var statement = connection.prepareStatement("""
                SELECT p.balance_cents, a.created_at_ms FROM money_accounts a
                JOIN money_balance_projection p ON p.account_id = a.account_id
                WHERE a.player_uuid = ?
                """)) {
            statement.setBytes(1, MoneySql.uuidBytes(player));
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) return snapshot(player, BankTaxAccrual.State.initial(now, 0), rateAt(now));
                balance = rows.getLong(1);
                createdAt = rows.getLong(2);
            }
        }
        List<Policy> policies = policies();
        if (policies.isEmpty() || policies.getFirst().at() > now) {
            return snapshot(player, BankTaxAccrual.State.initial(now, balance), 0);
        }
        long from = Math.max(createdAt, policies.getFirst().at());
        BigInteger numerator = BigInteger.ZERO;
        try (var statement = connection.prepareStatement(
                "SELECT accrued_at_ms, accrual_numerator FROM bank_tax_accounts WHERE player_uuid = ?")) {
            statement.setBytes(1, MoneySql.uuidBytes(player));
            try (var rows = statement.executeQuery()) {
                if (rows.next()) {
                    from = rows.getLong(1);
                    numerator = new BigInteger(rows.getString(2));
                }
            }
        }
        // Wall-clock rollback must not reopen a settled interval or double accrue.
        long until = Math.max(from, now);
        var state = new BankTaxAccrual.State(from, balance, numerator);
        int period = periodDays.getAsInt();
        long collected = 0;
        int rate = 0;
        for (Policy policy : policies) {
            if (policy.at() <= from) { rate = policy.rate(); continue; }
            if (policy.at() > until) break;
            var result = BankTaxAccrual.advance(state, policy.at(), rate, period);
            collected = Math.addExact(collected, result.collectedCents());
            state = result.state();
            rate = policy.rate();
        }
        var result = BankTaxAccrual.advance(state, until, rate, period);
        collected = Math.addExact(collected, result.collectedCents());
        state = result.state();
        if (collected > 0) {
            collecting = true;
            try {
                long left = collected;
                int part = 0;
                while (left > 0) {
                    long amount = Math.min(maximumTransaction, left);
                    UUID id = UUID.nameUUIDFromBytes(("bank-tax:" + player + ":" + from + ":" + until
                            + ":" + part++).getBytes(StandardCharsets.UTF_8));
                    var posted = port.post(new MoneyTransactionRequest(id, MoneyOperationType.DEBIT_TO_SYSTEM,
                            MoneyTransactionReason.BANK_TAX, List.of(
                                    new LedgerPosting(new PlayerMoneyAccount(player), LedgerDirection.DEBIT, MoneyAmount.ofCents(amount)),
                                    new LedgerPosting(MoneySystemAccount.BANK_TAX_SINK, LedgerDirection.CREDIT, MoneyAmount.ofCents(amount))),
                            MoneyMetadata.empty()), until);
                    if (!posted.applied()) throw new SQLException("Bank tax posting failed: " + posted.failureCode());
                    left -= amount;
                }
            } finally { collecting = false; }
        }
        try (var statement = connection.prepareStatement("""
                INSERT INTO bank_tax_accounts(player_uuid, accrued_at_ms, accrual_numerator) VALUES (?, ?, ?)
                ON CONFLICT(player_uuid) DO UPDATE SET accrued_at_ms = excluded.accrued_at_ms,
                    accrual_numerator = excluded.accrual_numerator
                """)) {
            statement.setBytes(1, MoneySql.uuidBytes(player));
            statement.setLong(2, state.atMillis());
            statement.setString(3, state.accrualNumerator().toString());
            statement.executeUpdate();
        }
        return snapshot(player, state, rate);
    }

    long reserved(UUID player, long balance) throws SQLException {
        if (collecting) return 0;
        try (var statement = connection.prepareStatement(
                "SELECT accrued_at_ms, accrual_numerator FROM bank_tax_accounts WHERE player_uuid = ?")) {
            statement.setBytes(1, MoneySql.uuidBytes(player));
            try (var rows = statement.executeQuery()) {
                return rows.next() ? new BankTaxAccrual.State(rows.getLong(1), balance,
                        new BigInteger(rows.getString(2))).reservedCents() : 0;
            }
        }
    }

    List<UUID> accountsAfter(long afterId, int limit) throws SQLException {
        List<UUID> result = new ArrayList<>();
        try (var statement = connection.prepareStatement("""
                SELECT player_uuid FROM money_accounts WHERE kind = 'PLAYER' AND account_id > ?
                AND state = 'ACTIVE' ORDER BY account_id LIMIT ?
                """)) {
            statement.setLong(1, afterId); statement.setInt(2, limit);
            try (var rows = statement.executeQuery()) { while (rows.next()) result.add(MoneySql.uuid(rows.getBytes(1))); }
        }
        return List.copyOf(result);
    }

    private int rateAt(long at) throws SQLException {
        int rate = 0;
        for (var policy : policies()) if (policy.at() <= at) rate = policy.rate();
        return rate;
    }

    private List<Policy> policies() throws SQLException {
        List<Policy> result = new ArrayList<>();
        try (var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT effective_at_ms, daily_basis_points FROM bank_tax_policies ORDER BY effective_at_ms")) {
            while (rows.next()) result.add(new Policy(rows.getLong(1), rows.getInt(2)));
        }
        return result;
    }

    private BankSnapshot snapshot(UUID player, BankTaxAccrual.State state, int rate) {
        int period = periodDays.getAsInt();
        return new BankSnapshot(player, state.balanceCents(), state.reservedCents(), state.availableCents(), rate,
                BankTaxAccrual.nextCollection(state.atMillis(), period), state.nextChargeCents(rate, period));
    }

    private record Policy(long at, int rate) { }
    @FunctionalInterface interface PostingPort {
        MoneyTransactionResult post(MoneyTransactionRequest request, long now) throws SQLException;
    }
}
