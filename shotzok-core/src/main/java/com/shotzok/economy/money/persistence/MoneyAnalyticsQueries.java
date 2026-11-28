package com.shotzok.economy.money.persistence;

import com.shotzok.economy.money.MoneyEconomyInsights;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** Runs only on the existing Money worker and connection. No schema changes and no writes. */
final class MoneyAnalyticsQueries {
    private MoneyAnalyticsQueries() { }

    static MoneyEconomyInsights insights(Connection db, long from, long to, long previousFrom,
                                         long previousTo, Instant now) throws SQLException {
        long bank = 0, backing = 0, escrow = 0, active = 0, frozen = 0, pending = 0;
        try (var q = db.prepareStatement("""
                SELECT a.kind, a.system_code, SUM(p.balance_cents)
                FROM money_accounts a JOIN money_balance_projection p USING(account_id)
                GROUP BY a.kind, a.system_code
                """); var rows = q.executeQuery()) {
            while (rows.next()) {
                if ("PLAYER".equals(rows.getString(1))) bank += rows.getLong(3);
                else if ("cash_backing".equals(rows.getString(2))) backing = rows.getLong(3);
                else if ("bounty_escrow".equals(rows.getString(2))) escrow = rows.getLong(3);
            }
        }
        try (var q = db.prepareStatement("""
                SELECT state, frozen, SUM(denomination_cents * bills)
                FROM cash_tokens WHERE state <> 'SPENT' GROUP BY state, frozen
                """); var rows = q.executeQuery()) {
            while (rows.next()) {
                if (rows.getInt(2) == 1) frozen += rows.getLong(3);
                else if ("ACTIVE".equals(rows.getString(1))) active += rows.getLong(3);
                else pending += rows.getLong(3);
            }
        }
        // Window functions keep the population-sized sort inside SQLite, not on the game heap.
        int accounts = 0;
        long median = 0;
        double share = Double.NaN;
        try (var q = db.prepareStatement("""
                WITH balances AS (
                    SELECT p.balance_cents AS cents, ROW_NUMBER() OVER (ORDER BY p.balance_cents) AS n,
                           COUNT(*) OVER () AS population
                    FROM money_accounts a JOIN money_balance_projection p USING(account_id)
                    WHERE a.kind = 'PLAYER'
                )
                SELECT COUNT(*), COALESCE(AVG(CASE WHEN n IN ((population+1)/2, (population+2)/2)
                    THEN cents END), 0),
                    SUM(CASE WHEN n > population - (population+9)/10 THEN cents ELSE 0 END), SUM(cents)
                FROM balances
                """); var row = q.executeQuery()) {
            if (row.next()) {
                accounts = row.getInt(1); median = Math.round(row.getDouble(2));
                if (row.getLong(4) > 0) share = 100.0 * row.getLong(3) / row.getLong(4);
            }
        }
        var flows = new ArrayList<MoneyEconomyInsights.Flow>();
        try (var q = db.prepareStatement("""
                WITH changes AS (
                    SELECT t.operation_id, t.reason_code, SUM(e.delta_cents) AS change
                    FROM money_transactions t JOIN money_ledger_entries e USING(operation_id)
                    JOIN money_accounts a USING(account_id)
                    WHERE t.state = 'POSTED' AND t.decided_at_ms >= ? AND t.decided_at_ms < ?
                      AND (a.kind = 'PLAYER' OR a.system_code IN ('cash_backing', 'bounty_escrow'))
                    GROUP BY t.operation_id, t.reason_code
                )
                SELECT reason_code, SUM(MAX(change, 0)), SUM(MAX(-change, 0)) FROM changes
                GROUP BY reason_code HAVING SUM(ABS(change)) > 0 ORDER BY SUM(ABS(change)) DESC, reason_code
                """)) {
            window(q, from, to);
            try (var rows = q.executeQuery()) {
                while (rows.next()) flows.add(new MoneyEconomyInsights.Flow(rows.getString(1), rows.getLong(2), rows.getLong(3)));
            }
        }
        var actions = new ArrayList<MoneyEconomyInsights.Action>();
        action(db, actions, "sell-completed", "SELECT COUNT(*), COUNT(DISTINCT player_uuid) FROM sell_receipts WHERE completed_at_ms >= ? AND completed_at_ms < ?", from, to);
        action(db, actions, "auction-listed", "SELECT COUNT(*), COUNT(DISTINCT seller_uuid) FROM auction_listings WHERE activated_at_ms >= ? AND activated_at_ms < ?", from, to);
        action(db, actions, "auction-bought", "SELECT COUNT(*), COUNT(DISTINCT buyer_uuid) FROM auction_listings WHERE state = 'SOLD' AND terminal_at_ms >= ? AND terminal_at_ms < ?", from, to);
        action(db, actions, "pay-completed", """
                SELECT COUNT(DISTINCT t.operation_id), COUNT(DISTINCT a.player_uuid)
                FROM money_transactions t JOIN money_ledger_entries e USING(operation_id)
                JOIN money_accounts a USING(account_id)
                WHERE t.state = 'POSTED' AND t.reason_code IN ('PLAYER_TRANSFER', 'TAXED_PLAYER_TRANSFER')
                  AND e.delta_cents < 0 AND a.kind = 'PLAYER' AND t.decided_at_ms >= ? AND t.decided_at_ms < ?
                """, from, to);
        var market = new ArrayList<MoneyEconomyInsights.Market>();
        try (var q = db.prepareStatement("""
                SELECT material_key, COUNT(*), SUM(quantity), SUM(price_cents),
                    (SELECT SUM(old.price_cents) * 1.0 / SUM(old.quantity) FROM auction_listings old
                     WHERE old.material_key = current.material_key AND old.state = 'SOLD'
                       AND old.terminal_at_ms >= ? AND old.terminal_at_ms < ?)
                FROM auction_listings current
                WHERE state = 'SOLD' AND terminal_at_ms >= ? AND terminal_at_ms < ?
                GROUP BY material_key ORDER BY COUNT(*) DESC, material_key LIMIT 5
                """)) {
            q.setLong(1, previousFrom); q.setLong(2, previousTo); q.setLong(3, from); q.setLong(4, to);
            try (var rows = q.executeQuery()) {
                while (rows.next()) {
                    double before = rows.getDouble(5);
                    Double previous = rows.wasNull() ? null : before;
                    market.add(new MoneyEconomyInsights.Market(rows.getString(1), rows.getLong(2), rows.getLong(3), rows.getLong(4), previous));
                }
            }
        }
        return new MoneyEconomyInsights(now, bank, backing, active, frozen, pending, escrow,
                accounts, median, share, flows, actions, market);
    }

    private static void action(Connection db, List<MoneyEconomyInsights.Action> out, String key,
                               String sql, long from, long to) throws SQLException {
        try (var q = db.prepareStatement(sql)) {
            window(q, from, to);
            try (var row = q.executeQuery()) {
                row.next(); out.add(new MoneyEconomyInsights.Action(key, row.getLong(1), row.getInt(2)));
            }
        }
    }

    private static void window(PreparedStatement q, long from, long to) throws SQLException {
        q.setLong(1, from); q.setLong(2, to);
    }
}
