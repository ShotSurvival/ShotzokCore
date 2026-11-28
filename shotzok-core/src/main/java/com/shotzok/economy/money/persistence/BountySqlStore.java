package com.shotzok.economy.money.persistence;

import com.shotzok.bounty.BountyAggregateSnapshot;
import com.shotzok.bounty.BountyReconciliationReport;
import com.shotzok.economy.money.MoneyAmount;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Owns every bounty table read and write.
 *
 * <p>All mutating methods must be called inside a transaction that also carries the matching
 * Money postings, so a bounty row can never exist without its exact posted ledger proof. The
 * schema triggers enforce that independently.</p>
 */
final class BountySqlStore {
    private final Connection connection;
    private final Clock clock;

    BountySqlStore(Connection connection, Clock clock) {
        this.connection = Objects.requireNonNull(connection, "connection");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    BountyAggregateSnapshot findAggregate(UUID targetId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT total_cents, version, contribution_count, created_at_ms, updated_at_ms
                FROM bounty_aggregates
                WHERE target_uuid = ?
                """)) {
            statement.setBytes(1, MoneySql.uuidBytes(targetId));
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return null;
                }
                return new BountyAggregateSnapshot(
                        targetId,
                        MoneyAmount.ofCents(result.getLong("total_cents")),
                        result.getLong("version"),
                        result.getInt("contribution_count"),
                        result.getLong("created_at_ms"),
                        result.getLong("updated_at_ms"));
            }
        }
    }

    boolean contributionExists(UUID contributionId) throws SQLException {
        return exists(
                "SELECT 1 FROM bounty_contributions WHERE contribution_id = ?",
                contributionId);
    }

    boolean payoutExists(UUID payoutId) throws SQLException {
        return exists("SELECT 1 FROM bounty_payouts WHERE payout_id = ?", payoutId);
    }

    /**
     * Applies a contribution to the aggregate, creating it at version 1 when absent.
     *
     * @return the aggregate as it stands after the contribution
     */
    BountyAggregateSnapshot addToAggregate(
            UUID targetId,
            BountyAggregateSnapshot existing,
            MoneyAmount amount,
            long now
    ) throws SQLException {
        if (existing == null) {
            try (PreparedStatement statement = connection.prepareStatement(
                    """
                    INSERT INTO bounty_aggregates(
                        target_uuid, total_cents, version, contribution_count,
                        created_at_ms, updated_at_ms
                    ) VALUES (?, ?, 1, 1, ?, ?)
                    """)) {
                statement.setBytes(1, MoneySql.uuidBytes(targetId));
                statement.setLong(2, amount.cents());
                statement.setLong(3, now);
                statement.setLong(4, now);
                requireSingleUpdate(statement, "insert bounty aggregate");
            }
            return new BountyAggregateSnapshot(targetId, amount, 1L, 1, now, now);
        }

        MoneyAmount total = existing.total().plus(amount);
        long version = Math.addExact(existing.version(), 1L);
        int count = Math.addExact(existing.contributionCount(), 1);
        long updatedAt = Math.max(now, existing.updatedAtMillis());
        try (PreparedStatement statement = connection.prepareStatement(
                """
                UPDATE bounty_aggregates
                SET total_cents = ?, version = ?, contribution_count = ?, updated_at_ms = ?
                WHERE target_uuid = ? AND version = ?
                """)) {
            statement.setLong(1, total.cents());
            statement.setLong(2, version);
            statement.setInt(3, count);
            statement.setLong(4, updatedAt);
            statement.setBytes(5, MoneySql.uuidBytes(targetId));
            statement.setLong(6, existing.version());
            requireSingleUpdate(statement, "advance bounty aggregate");
        }
        return new BountyAggregateSnapshot(
                targetId,
                total,
                version,
                count,
                existing.createdAtMillis(),
                updatedAt);
    }

    /** Clears the exact claimed aggregate version, leaving the row for settlement lineage. */
    void clearAggregate(BountyAggregateSnapshot claimed, long now) throws SQLException {
        long updatedAt = Math.max(now, claimed.updatedAtMillis());
        try (PreparedStatement statement = connection.prepareStatement(
                """
                UPDATE bounty_aggregates
                SET total_cents = 0, version = ?, updated_at_ms = ?
                WHERE target_uuid = ? AND version = ? AND total_cents = ?
                """)) {
            statement.setLong(1, Math.addExact(claimed.version(), 1L));
            statement.setLong(2, updatedAt);
            statement.setBytes(3, MoneySql.uuidBytes(claimed.targetId()));
            statement.setLong(4, claimed.version());
            statement.setLong(5, claimed.total().cents());
            requireSingleUpdate(statement, "clear bounty aggregate");
        }
    }

    void insertContribution(
            UUID contributionId,
            UUID moneyOperationId,
            UUID targetId,
            UUID contributorId,
            MoneyAmount amount,
            long aggregateVersion,
            long now
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                INSERT INTO bounty_contributions(
                    contribution_id, money_operation_id, target_uuid, contributor_uuid,
                    amount_cents, aggregate_version, state, settled_payout_id, created_at_ms
                ) VALUES (?, ?, ?, ?, ?, ?, 'ACTIVE', NULL, ?)
                """)) {
            statement.setBytes(1, MoneySql.uuidBytes(contributionId));
            statement.setBytes(2, MoneySql.uuidBytes(moneyOperationId));
            statement.setBytes(3, MoneySql.uuidBytes(targetId));
            statement.setBytes(4, MoneySql.uuidBytes(contributorId));
            statement.setLong(5, amount.cents());
            statement.setLong(6, aggregateVersion);
            statement.setLong(7, now);
            requireSingleUpdate(statement, "insert bounty contribution");
        }
    }

    /**
     * Settles every active contribution for the target.
     *
     * @return the exact settled total, which must equal the claimed aggregate
     */
    MoneyAmount settleContributions(UUID targetId, UUID payoutId) throws SQLException {
        MoneyAmount settled = activeContributionTotal(targetId);
        try (PreparedStatement statement = connection.prepareStatement(
                """
                UPDATE bounty_contributions
                SET state = 'SETTLED', settled_payout_id = ?
                WHERE target_uuid = ? AND state = 'ACTIVE'
                """)) {
            statement.setBytes(1, MoneySql.uuidBytes(payoutId));
            statement.setBytes(2, MoneySql.uuidBytes(targetId));
            if (statement.executeUpdate() < 1) {
                throw new SQLException("Could not settle bounty contributions.");
            }
        }
        return settled;
    }

    void insertPayout(
            UUID payoutId,
            UUID moneyOperationId,
            UUID targetId,
            UUID recipientId,
            MoneyAmount amount,
            long claimedVersion,
            String cause,
            long now
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                INSERT INTO bounty_payouts(
                    payout_id, money_operation_id, target_uuid, recipient_uuid,
                    amount_cents, claimed_version, cause, created_at_ms
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            statement.setBytes(1, MoneySql.uuidBytes(payoutId));
            statement.setBytes(2, MoneySql.uuidBytes(moneyOperationId));
            statement.setBytes(3, MoneySql.uuidBytes(targetId));
            statement.setBytes(4, MoneySql.uuidBytes(recipientId));
            statement.setLong(5, amount.cents());
            statement.setLong(6, claimedVersion);
            statement.setString(7, cause);
            statement.setLong(8, now);
            requireSingleUpdate(statement, "insert bounty payout");
        }
    }

    List<BountyAggregateSnapshot> activeAggregates(int limit) throws SQLException {
        if (limit < 1 || limit > 100_000) {
            throw new SQLException("Bounty index bound is invalid.");
        }
        List<BountyAggregateSnapshot> active = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT target_uuid, total_cents, version, contribution_count,
                       created_at_ms, updated_at_ms
                FROM bounty_aggregates
                WHERE total_cents > 0
                ORDER BY total_cents DESC, updated_at_ms DESC
                LIMIT ?
                """)) {
            statement.setInt(1, limit);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    active.add(new BountyAggregateSnapshot(
                            MoneySql.uuid(result.getBytes("target_uuid")),
                            MoneyAmount.ofCents(result.getLong("total_cents")),
                            result.getLong("version"),
                            result.getInt("contribution_count"),
                            result.getLong("created_at_ms"),
                            result.getLong("updated_at_ms")));
                }
            }
        }
        return List.copyOf(active);
    }

    /**
     * Proves that active bounty liabilities exactly equal the bounty escrow backing.
     *
     * <p>Three independent figures must agree: the sum of active aggregates, the sum of
     * unsettled contributions, and the authoritative Money projection for the escrow
     * account. Per-target agreement is checked as well, so an aggregate can never drift
     * from the contributions that fund it.</p>
     */
    BountyReconciliationReport reconcile() throws SQLException {
        List<String> violations = new ArrayList<>();
        BigInteger liabilities = sum("SELECT COALESCE(SUM(total_cents), 0) FROM bounty_aggregates");
        BigInteger backing = sum(
                "SELECT COALESCE(SUM(amount_cents), 0) FROM bounty_contributions WHERE state = 'ACTIVE'");
        BigInteger escrow = sum(
                """
                SELECT COALESCE(projection.balance_cents, 0)
                FROM money_accounts account
                JOIN money_balance_projection projection
                  ON projection.account_id = account.account_id
                WHERE account.kind = 'SYSTEM' AND account.system_code = 'bounty_escrow'
                """);

        if (!liabilities.equals(escrow)) {
            violations.add("Active bounty liabilities " + liabilities
                    + " do not equal bounty escrow backing " + escrow + ".");
        }
        if (!backing.equals(escrow)) {
            violations.add("Unsettled bounty contributions " + backing
                    + " do not equal bounty escrow backing " + escrow + ".");
        }
        if (escrow.signum() < 0) {
            violations.add("Bounty escrow backing is negative: " + escrow + ".");
        }
        violations.addAll(perTargetViolations());

        int activeCount = countActive();
        return new BountyReconciliationReport(
                true,
                amount(liabilities, violations, "liabilities"),
                amount(backing, violations, "contribution backing"),
                amount(escrow, violations, "escrow balance"),
                activeCount,
                violations);
    }

    private List<String> perTargetViolations() throws SQLException {
        List<String> violations = new ArrayList<>();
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
                WHERE aggregate.total_cents <> COALESCE((
                          SELECT SUM(contribution.amount_cents)
                          FROM bounty_contributions contribution
                          WHERE contribution.target_uuid = aggregate.target_uuid
                            AND contribution.state = 'ACTIVE'
                      ), 0)
                LIMIT 50
                """);
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                violations.add("Bounty aggregate for "
                        + MoneySql.uuid(result.getBytes("target_uuid"))
                        + " holds " + result.getLong("total_cents")
                        + " but its active contributions total "
                        + result.getLong("active_cents") + ".");
            }
        }
        return violations;
    }

    private int countActive() throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT COUNT(*) FROM bounty_aggregates WHERE total_cents > 0");
             ResultSet result = statement.executeQuery()) {
            return result.next() ? result.getInt(1) : 0;
        }
    }

    private MoneyAmount amount(BigInteger value, List<String> violations, String label) {
        if (value.signum() < 0 || value.bitLength() > 63) {
            violations.add("Bounty " + label + " is outside the supported range: " + value + ".");
            return MoneyAmount.ZERO;
        }
        long cents = value.longValueExact();
        if (cents > MoneyAmount.HARD_MAX_CENTS) {
            violations.add("Bounty " + label + " exceeds the Money maximum: " + value + ".");
            return MoneyAmount.ZERO;
        }
        return MoneyAmount.ofCents(cents);
    }

    private BigInteger sum(String sql) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet result = statement.executeQuery()) {
            if (!result.next()) {
                return BigInteger.ZERO;
            }
            return BigInteger.valueOf(result.getLong(1));
        }
    }

    private MoneyAmount activeContributionTotal(UUID targetId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT COALESCE(SUM(amount_cents), 0)
                FROM bounty_contributions
                WHERE target_uuid = ? AND state = 'ACTIVE'
                """)) {
            statement.setBytes(1, MoneySql.uuidBytes(targetId));
            try (ResultSet result = statement.executeQuery()) {
                long cents = result.next() ? result.getLong(1) : 0L;
                if (cents < 0L || cents > MoneyAmount.HARD_MAX_CENTS) {
                    throw new SQLException("Active bounty contribution total is out of range.");
                }
                return MoneyAmount.ofCents(cents);
            }
        }
    }

    long now() {
        return Math.max(0L, clock.millis());
    }

    private boolean exists(String sql, UUID id) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setBytes(1, MoneySql.uuidBytes(id));
            try (ResultSet result = statement.executeQuery()) {
                return result.next();
            }
        }
    }

    private static void requireSingleUpdate(PreparedStatement statement, String action)
            throws SQLException {
        if (statement.executeUpdate() != 1) {
            throw new SQLException("Could not " + action + ".");
        }
    }
}
