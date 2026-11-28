package com.shotzok.economy.money.persistence;

import com.shotzok.economy.bank.*;
import com.shotzok.economy.money.*;
import java.io.IOException;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;

/** Cash registry and ledger posting share the caller's SQLite transaction. */
final class CashSqlStore {
    private final Connection db;
    private final BankTaxSqlStore.PostingPort money;
    private final CheckoutPort checkout;
    interface CheckoutPort { void settle(CashCheckout checkout) throws SQLException; }
    CashSqlStore(Connection db, BankTaxSqlStore.PostingPort money, CheckoutPort checkout) { this.db = db; this.money = money; this.checkout = checkout; }

    Optional<CashOperation> operation(UUID operation) throws SQLException {
        try (var query = db.prepareStatement("SELECT plan_bytes, plan_hash, state, failure_code FROM cash_operations WHERE operation_id = ?")) {
            query.setBytes(1, MoneySql.uuidBytes(operation));
            try (var row = query.executeQuery()) { return row.next() ? Optional.of(new CashOperation(decode(row.getBytes(1), row.getBytes(2)),
                    new CashResult(CashResult.State.valueOf(row.getString(3)), row.getString(4)))) : Optional.empty(); }
        }
    }

    CashResult prepare(CashPlan plan, long now) throws SQLException {
        if (plan.kind() == CashPlan.Kind.REISSUE) return rejected("REVIEW_ONLY_OPERATION");
        try (var query = db.prepareStatement("SELECT state, failure_code, plan_hash FROM cash_operations WHERE operation_id = ?")) {
            query.setBytes(1, MoneySql.uuidBytes(plan.operation()));
            try (var row = query.executeQuery()) {
                if (row.next()) return MessageDigest.isEqual(row.getBytes(3), plan.hash())
                        ? new CashResult(CashResult.State.valueOf(row.getString(1)), row.getString(2))
                        : rejected("CONFLICTING_IDEMPOTENCY_KEY");
            }
        }
        if (pending(plan.player()).isPresent()) return rejected("BUSY");
        for (CashToken token : plan.inputs()) {
            String status = validate(token);
            if (!status.equals("ACTIVE")) {
                if (status.equals("SPENT") || status.equals("RESERVED")) flag(token, "REUSE", "Consumed or reserved cash presented by " + plan.player(), now);
                return rejected(status.equals("FROZEN") ? "CASH_FROZEN" : "INVALID_CASH");
            }
        }
        for (CashToken token : plan.outputs()) {
            try (var query = db.prepareStatement("SELECT 1 FROM cash_tokens WHERE serial = ?")) {
                query.setBytes(1, MoneySql.uuidBytes(token.serial()));
                try (var rows = query.executeQuery()) { if (rows.next()) return rejected("SERIAL_CONFLICT"); }
            }
        }
        CashResult result = new CashResult(CashResult.State.PREPARED, "");
        if (plan.kind() == CashPlan.Kind.DEPOSIT || plan.kind() == CashPlan.Kind.CHECKOUT) {
            // Prove credit capacity before asking the main thread to remove any cash.
            MoneySql.execute(db, "SAVEPOINT cash_credit_preview");
            MoneyTransactionResult preview;
            try { preview = post(plan, false, now); }
            finally {
                MoneySql.execute(db, "ROLLBACK TO cash_credit_preview");
                MoneySql.execute(db, "RELEASE cash_credit_preview");
            }
            if (!preview.applied()) result = rejected(preview.failureCode());
        }
        if (plan.kind() == CashPlan.Kind.WITHDRAW) {
            var posted = post(plan, true, now);
            if (!posted.applied()) result = rejected(posted.failureCode().isBlank() ? posted.status().name() : posted.failureCode());
        }
        try (var insert = db.prepareStatement("""
                INSERT INTO cash_operations(operation_id, player_uuid, kind, state, failure_code,
                    plan_bytes, plan_hash, created_at_ms) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            insert.setBytes(1, MoneySql.uuidBytes(plan.operation())); insert.setBytes(2, MoneySql.uuidBytes(plan.player()));
            insert.setString(3, plan.kind().name()); insert.setString(4, result.state().name());
            insert.setString(5, result.failureCode()); insert.setBytes(6, plan.encode()); insert.setBytes(7, plan.hash());
            insert.setLong(8, now); insert.executeUpdate();
        }
        if (!result.prepared()) return result;
        for (CashToken token : plan.inputs()) {
            try (var update = db.prepareStatement("UPDATE cash_tokens SET state = ?, consumed_by = ? WHERE serial = ? AND state = 'ACTIVE' AND frozen = 0")) {
                update.setString(1, plan.kind() == CashPlan.Kind.REBUNDLE ? "SPENT" : "RESERVED");
                update.setBytes(2, MoneySql.uuidBytes(plan.operation())); update.setBytes(3, MoneySql.uuidBytes(token.serial()));
                if (update.executeUpdate() != 1) throw new SQLException("Cash reservation changed unexpectedly");
            }
        }
        for (CashToken token : plan.outputs()) {
            try (var insert = db.prepareStatement("""
                    INSERT INTO cash_tokens(serial, denomination_cents, bills, authentication_hash, issued_by, state)
                    VALUES (?, ?, ?, ?, ?, 'ISSUED')
                    """)) {
                insert.setBytes(1, MoneySql.uuidBytes(token.serial())); insert.setLong(2, token.denominationCents());
                insert.setInt(3, token.bills()); insert.setBytes(4, token.authenticationHash());
                insert.setBytes(5, MoneySql.uuidBytes(plan.operation())); insert.executeUpdate();
            }
        }
        return result;
    }

    CashResult complete(UUID operation, UUID player, byte[] inventoryProof, long now) throws SQLException {
        CashPlan plan;
        try (var query = db.prepareStatement("SELECT plan_bytes, plan_hash, state, failure_code FROM cash_operations WHERE operation_id = ? AND player_uuid = ?")) {
            query.setBytes(1, MoneySql.uuidBytes(operation)); query.setBytes(2, MoneySql.uuidBytes(player));
            try (var rows = query.executeQuery()) {
                if (!rows.next()) return rejected("UNKNOWN_OPERATION");
                if (!MessageDigest.isEqual(rows.getBytes(2), inventoryProof)) return rejected("INVALID_INVENTORY_PROOF");
                String state = rows.getString(3);
                if (!state.equals("PREPARED")) return new CashResult(CashResult.State.valueOf(state), rows.getString(4));
                plan = decode(rows.getBytes(1), rows.getBytes(2));
            }
        }
        try (var query = db.prepareStatement("SELECT 1 FROM cash_tokens WHERE (issued_by = ? OR consumed_by = ?) AND frozen = 1 LIMIT 1")) {
            query.setBytes(1, MoneySql.uuidBytes(operation)); query.setBytes(2, MoneySql.uuidBytes(operation));
            try (var rows = query.executeQuery()) { if (rows.next()) return new CashResult(CashResult.State.FROZEN, "CASH_FROZEN"); }
        }
        if (plan.kind() == CashPlan.Kind.DEPOSIT || plan.kind() == CashPlan.Kind.CHECKOUT) {
            var posted = post(plan, false, now);
            if (!posted.applied()) return rejected(posted.failureCode());
        }
        // Cash conversion and the frozen purchase are one commit. Rejected purchases retain
        // their full converted value in the bank, while successful ones leave only change.
        if (plan.checkout() != null) checkout.settle(plan.checkout());
        try (var update = db.prepareStatement("UPDATE cash_tokens SET state = 'SPENT' WHERE consumed_by = ? AND state = 'RESERVED'")) {
            update.setBytes(1, MoneySql.uuidBytes(operation)); update.executeUpdate();
        }
        try (var update = db.prepareStatement("UPDATE cash_tokens SET state = 'ACTIVE' WHERE issued_by = ? AND state = 'ISSUED'")) {
            update.setBytes(1, MoneySql.uuidBytes(operation)); update.executeUpdate();
        }
        try (var update = db.prepareStatement("UPDATE cash_operations SET state = 'COMPLETED' WHERE operation_id = ? AND state = 'PREPARED'")) {
            update.setBytes(1, MoneySql.uuidBytes(operation));
            if (update.executeUpdate() != 1) throw new SQLException("Cash completion lost its precondition");
        }
        return new CashResult(CashResult.State.COMPLETED, "");
    }

    Optional<CashPlan> pending(UUID player) throws SQLException {
        try (var query = db.prepareStatement("SELECT plan_bytes, plan_hash FROM cash_operations WHERE player_uuid = ? AND state = 'PREPARED'")) {
            query.setBytes(1, MoneySql.uuidBytes(player));
            try (var rows = query.executeQuery()) { return rows.next() ? Optional.of(decode(rows.getBytes(1), rows.getBytes(2))) : Optional.empty(); }
        }
    }

    String validate(CashToken token) throws SQLException {
        try (var query = db.prepareStatement("SELECT denomination_cents, bills, authentication_hash, state, frozen FROM cash_tokens WHERE serial = ?")) {
            query.setBytes(1, MoneySql.uuidBytes(token.serial()));
            try (var rows = query.executeQuery()) {
                if (!rows.next() || rows.getLong(1) != token.denominationCents() || rows.getInt(2) != token.bills()
                        || !MessageDigest.isEqual(rows.getBytes(3), token.authenticationHash())) return "INVALID";
                return rows.getBoolean(5) ? "FROZEN" : rows.getString(4);
            }
        }
    }
    long reservedIncoming(UUID player, UUID excludingOperation) throws SQLException {
        try (var query = db.prepareStatement("""
                SELECT COALESCE(SUM(t.denomination_cents * t.bills), 0) FROM cash_tokens t
                JOIN cash_operations o ON o.operation_id = t.consumed_by
                WHERE o.player_uuid = ? AND o.state = 'PREPARED' AND t.state = 'RESERVED'
                  AND o.operation_id <> ?
                """)) {
            query.setBytes(1, MoneySql.uuidBytes(player)); query.setBytes(2, MoneySql.uuidBytes(excludingOperation));
            try (var row = query.executeQuery()) { row.next(); return row.getLong(1); }
        }
    }

    long flag(CashToken token, String action, String evidence, long now) throws SQLException {
        return flagStack(List.of(token), action, evidence, now);
    }

    long flagStack(List<CashToken> tokens, String action, String evidence, long now) throws SQLException {
        if (tokens.isEmpty() || tokens.size() > 64 || evidence.isBlank() || evidence.length() > 1024 || action.length() > 32)
            throw new IllegalArgumentException("Invalid cash evidence");
        List<CashToken> authentic = new ArrayList<>();
        for (var token : tokens) if (!validate(token).equals("INVALID")) authentic.add(token);
        if (authentic.isEmpty()) return 0; // A forged identity cannot freeze authentic cash.
        long id = 0;
        for (var token : authentic) {
            try (var query = db.prepareStatement("SELECT case_id FROM cash_case_members WHERE serial = ? ORDER BY case_id LIMIT 1")) {
                query.setBytes(1, MoneySql.uuidBytes(token.serial()));
                try (var rows = query.executeQuery()) { if (rows.next()) { id = rows.getLong(1); break; } }
            }
        }
        if (id == 0) {
            try (var insert = db.prepareStatement("INSERT INTO cash_cases(serial, status, created_at_ms, updated_at_ms) VALUES (?, 'OPEN', ?, ?)")) {
                insert.setBytes(1, MoneySql.uuidBytes(authentic.getFirst().serial())); insert.setLong(2, now); insert.setLong(3, now); insert.executeUpdate();
            }
            try (var query = db.prepareStatement("SELECT case_id FROM cash_cases WHERE serial = ?")) {
                query.setBytes(1, MoneySql.uuidBytes(authentic.getFirst().serial()));
                try (var rows = query.executeQuery()) { if (!rows.next()) throw new SQLException("Missing case"); id = rows.getLong(1); }
            }
        } else try (var update = db.prepareStatement("UPDATE cash_cases SET status = 'OPEN', updated_at_ms = MAX(updated_at_ms + 1, ?) WHERE case_id = ?")) {
            update.setLong(1, now); update.setLong(2, id); update.executeUpdate();
        }
        try (var insert = db.prepareStatement("INSERT OR IGNORE INTO cash_case_members(case_id, serial) VALUES (?, ?)")) {
            for (var token : authentic) { insert.setLong(1, id); insert.setBytes(2, MoneySql.uuidBytes(token.serial())); insert.executeUpdate(); }
        }
        try (var update = db.prepareStatement("""
                WITH RECURSIVE affected(serial) AS (
                    SELECT serial FROM cash_case_members WHERE case_id = ?
                    UNION SELECT child.serial FROM cash_tokens child
                    JOIN cash_tokens parent ON child.issued_by = parent.consumed_by
                    JOIN affected ON affected.serial = parent.serial
                    JOIN cash_operations op ON op.operation_id = child.issued_by AND op.kind = 'REBUNDLE'
                ) UPDATE cash_tokens SET frozen = 1 WHERE serial IN (SELECT serial FROM affected)
                """)) {
            update.setLong(1, id); update.executeUpdate();
        }
        event(id, "system", action, evidence, now); return id;
    }

    List<DupeCase> cases(long beforeId, int limit) throws SQLException {
        return cases(beforeId, limit, false);
    }

    List<DupeCase> cases(long beforeId, int limit, boolean notificationsOnly) throws SQLException {
        return cases(beforeId, limit, notificationsOnly, "ALL");
    }
    List<DupeCase> cases(long beforeId, int limit, boolean notificationsOnly, String filter) throws SQLException {
        if (beforeId < 0 || limit < 1 || limit > 100) throw new IllegalArgumentException("Invalid case page");
        List<DupeCase> result = new ArrayList<>();
        try (var query = db.prepareStatement("""
                SELECT c.case_id, c.serial,
                       (SELECT SUM(mt.denomination_cents * mt.bills) FROM cash_case_members m JOIN cash_tokens mt ON mt.serial = m.serial WHERE m.case_id = c.case_id),
                       1, c.status, c.reviewer,
                       c.updated_at_ms,
                       EXISTS(SELECT 1 FROM cash_case_members m JOIN cash_tokens mt ON mt.serial = m.serial WHERE m.case_id = c.case_id AND mt.frozen = 1),
                       COALESCE((SELECT detail FROM cash_case_events e WHERE e.case_id = c.case_id ORDER BY event_id DESC LIMIT 1), ''),
                       COALESCE((SELECT action FROM cash_case_events e WHERE e.case_id = c.case_id AND actor = 'system' ORDER BY event_id DESC LIMIT 1), 'DUPLICATE'),
                       COALESCE((SELECT detail FROM cash_case_events e WHERE e.case_id = c.case_id AND actor = 'system' ORDER BY event_id DESC LIMIT 1), '')
                FROM cash_cases c JOIN cash_tokens t ON t.serial = c.serial
                WHERE (? = 0 OR c.case_id < ?) AND (? = 0 OR c.updated_at_ms >
                    COALESCE((SELECT notified_at_ms FROM cash_case_notifications n WHERE n.case_id = c.case_id), -1))
                AND (? = 'ALL' OR c.status = ? OR (? = 'CLOSED' AND c.status IN ('RESOLVED','DISMISSED'))
                     OR (? = 'PENDING' AND c.status IN ('OPEN','INVESTIGATING')))
                ORDER BY c.case_id DESC LIMIT ?
                """)) {
            query.setLong(1, beforeId); query.setLong(2, beforeId); query.setInt(3, notificationsOnly ? 1 : 0); query.setString(4, filter); query.setString(5, filter); query.setString(6, filter); query.setString(7, filter); query.setInt(8, limit);
            try (var rows = query.executeQuery()) {
                while (rows.next()) result.add(new DupeCase(rows.getLong(1), MoneySql.uuid(rows.getBytes(2)),
                        Math.multiplyExact(rows.getLong(3), rows.getInt(4)), rows.getString(5), rows.getString(6),
                        rows.getLong(7), rows.getBoolean(8), rows.getString(9), rows.getString(10), rows.getString(11)));
            }
        }
        return List.copyOf(result);
    }

    void acknowledgeNotification(long caseId, long version) throws SQLException {
        try (var update = db.prepareStatement("""
                INSERT INTO cash_case_notifications(case_id, notified_at_ms) VALUES (?, ?)
                ON CONFLICT(case_id) DO UPDATE SET notified_at_ms = MAX(notified_at_ms, excluded.notified_at_ms)
                """)) {
            update.setLong(1, caseId); update.setLong(2, version); update.executeUpdate();
        }
    }
    List<CashCaseEvent> history(long id, long before) throws SQLException {
        List<CashCaseEvent> events = new ArrayList<>();
        try (var query = db.prepareStatement("SELECT event_id, actor, action, detail, created_at_ms FROM cash_case_events WHERE case_id = ? AND (? = 0 OR event_id < ?) ORDER BY event_id DESC LIMIT 10")) {
            query.setLong(1, id); query.setLong(2, before); query.setLong(3, before);
            try (var rows = query.executeQuery()) { while (rows.next()) events.add(new CashCaseEvent(rows.getLong(1), rows.getString(2), rows.getString(3), rows.getString(4), rows.getLong(5))); }
        }
        return List.copyOf(events);
    }

    boolean review(long id, String actor, String action, String detail, long now) throws SQLException {
        return review(id, -1, actor, action, detail, now);
    }
    boolean review(long id, long expectedVersion, String actor, String action, String detail, long now) throws SQLException {
        if (expectedVersion >= 0) {
            try (var query = db.prepareStatement("SELECT updated_at_ms FROM cash_cases WHERE case_id=?")) {
                query.setLong(1, id);
                try (var row = query.executeQuery()) { if (!row.next() || row.getLong(1) != expectedVersion) return false; }
            }
        }
        if (id <= 0 || actor.isBlank() || actor.length() > 64 || detail.isBlank() || detail.length() > 1024
                || !Set.of("ASSIGN", "NOTE", "RESOLVE", "DISMISS").contains(action)) throw new IllegalArgumentException("Invalid case action");
        String status = switch (action) { case "RESOLVE" -> "RESOLVED"; case "DISMISS" -> "DISMISSED"; default -> "INVESTIGATING"; };
        if (action.equals("NOTE")) {
            try (var update = db.prepareStatement("UPDATE cash_cases SET updated_at_ms = MAX(updated_at_ms + 1, ?) WHERE case_id = ?")) {
                update.setLong(1, now); update.setLong(2, id); if (update.executeUpdate() != 1) return false;
            }
            event(id, actor, action, detail, now); return true;
        }
        try (var update = db.prepareStatement("UPDATE cash_cases SET status = ?, reviewer = ?, updated_at_ms = MAX(updated_at_ms + 1, ?) WHERE case_id = ?")) {
            update.setString(1, status); update.setString(2, actor); update.setLong(3, now); update.setLong(4, id);
            if (update.executeUpdate() != 1) return false;
        }
        // Closing a case never silently releases frozen monetary claims.
        event(id, actor, action, detail, now);
        return true;
    }

    CashResult resolve(long id, long expectedVersion, UUID operation, UUID recipient,
                       String actor, String action, String reason, long now) throws SQLException {
        if (!Set.of("RELEASE", "REISSUE", "RESOLVE").contains(action) || actor.isBlank() || actor.length() > 64
                || reason.isBlank() || reason.length() > 900) throw new IllegalArgumentException("Invalid cash resolution");
        byte[] payload = CashToken.sha256((id + ":" + expectedVersion + ":" + recipient + ":" + actor.length() + ":" + actor
                + ":" + action + ":" + reason).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        try (var query = db.prepareStatement("SELECT payload_hash FROM cash_resolutions WHERE operation_id = ?")) {
            query.setBytes(1, MoneySql.uuidBytes(operation));
            try (var row = query.executeQuery()) {
                if (row.next()) return MessageDigest.isEqual(payload, row.getBytes(1))
                        ? new CashResult(CashResult.State.COMPLETED, "") : rejected("CONFLICTING_IDEMPOTENCY_KEY");
            }
        }
        byte[] root;
        try (var query = db.prepareStatement("SELECT serial, updated_at_ms, status FROM cash_cases WHERE case_id = ?")) {
            query.setLong(1, id);
            try (var rows = query.executeQuery()) {
                if (!rows.next() || rows.getLong(2) != expectedVersion) return rejected("STALE_CASE");
                root = rows.getBytes(1);
            }
        }
        List<UUID> affected = new ArrayList<>();
        List<CashToken> outstanding = new ArrayList<>();
        if (!action.equals("RESOLVE")) {
        try (var query = db.prepareStatement("""
                WITH RECURSIVE affected(serial) AS (
                    SELECT serial FROM cash_case_members WHERE case_id = ?
                    UNION SELECT child.serial FROM cash_tokens child
                    JOIN cash_tokens parent ON child.issued_by = parent.consumed_by
                    JOIN affected ON affected.serial = parent.serial
                    JOIN cash_operations op ON op.operation_id = child.issued_by AND op.kind = 'REBUNDLE'
                ) SELECT t.serial, t.state, t.frozen, op.plan_bytes, op.plan_hash FROM cash_tokens t
                JOIN affected a ON a.serial = t.serial JOIN cash_operations op ON op.operation_id = t.issued_by
                """)) {
            query.setLong(1, id);
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    UUID serial = MoneySql.uuid(rows.getBytes(1)); affected.add(serial);
                    String state = rows.getString(2);
                    if ((state.equals("ISSUED") || state.equals("RESERVED")) && !action.equals("RELEASE")) return rejected("PENDING_CASH_TRANSFER");
                    if (!state.equals("SPENT")) {
                        if (!rows.getBoolean(3)) return rejected("CASH_NOT_FROZEN");
                        var issuer = decode(rows.getBytes(4), rows.getBytes(5));
                        outstanding.add(issuer.outputs().stream().filter(token -> token.serial().equals(serial)).findFirst().orElseThrow());
                    }
                }
            }
        }
        if (outstanding.isEmpty()) return rejected("NO_UNSPENT_BACKING");
        if (outstanding.size() > 2304) return rejected("REVIEW_BATCH_TOO_LARGE");
        if (action.equals("RELEASE")) {
            // Any other unresolved case sharing the lineage must be resolved first.
            try (var query = db.prepareStatement("""
                    WITH RECURSIVE implicated(case_id, serial) AS (
                        SELECT m.case_id, m.serial FROM cash_cases c JOIN cash_case_members m ON m.case_id = c.case_id WHERE c.case_id <> ? AND c.status IN ('OPEN','INVESTIGATING')
                        UNION SELECT implicated.case_id, child.serial FROM implicated
                        JOIN cash_tokens parent ON parent.serial = implicated.serial
                        JOIN cash_operations op ON op.operation_id = parent.consumed_by AND op.kind = 'REBUNDLE'
                        JOIN cash_tokens child ON child.issued_by = op.operation_id
                    ) SELECT serial FROM implicated
                    """)) {
                query.setLong(1, id);
                try (var rows = query.executeQuery()) { while (rows.next()) if (affected.contains(MoneySql.uuid(rows.getBytes(1)))) return rejected("RELATED_CASE_OPEN"); }
            }
            try (var update = db.prepareStatement("UPDATE cash_tokens SET frozen = 0 WHERE serial = ?")) {
                for (UUID serial : affected) { update.setBytes(1, MoneySql.uuidBytes(serial)); update.executeUpdate(); }
            }
        } else {
            Objects.requireNonNull(recipient);
            CashPlan recovery = new CashPlan(operation, recipient, CashPlan.Kind.REISSUE, outstanding, List.of(), new byte[]{1}, new byte[]{1});
            MoneyTransactionResult posted = post(recovery, false, now);
            if (!posted.applied()) return rejected(posted.failureCode());
            try (var insert = db.prepareStatement("""
                    INSERT INTO cash_operations(operation_id, player_uuid, kind, state, failure_code, plan_bytes, plan_hash, created_at_ms)
                    VALUES (?, ?, 'REISSUE', 'COMPLETED', '', ?, ?, ?)
                    """)) {
                insert.setBytes(1, MoneySql.uuidBytes(operation)); insert.setBytes(2, MoneySql.uuidBytes(recipient));
                insert.setBytes(3, recovery.encode()); insert.setBytes(4, recovery.hash()); insert.setLong(5, now); insert.executeUpdate();
            }
            try (var update = db.prepareStatement("UPDATE cash_tokens SET state = 'SPENT', consumed_by = ? WHERE serial = ? AND state = 'ACTIVE' AND frozen = 1")) {
                for (var token : outstanding) {
                    update.setBytes(1, MoneySql.uuidBytes(operation)); update.setBytes(2, MoneySql.uuidBytes(token.serial()));
                    if (update.executeUpdate() != 1) throw new SQLException("Cash review lost frozen claim");
                }
            }
        }
        }
        try (var update = db.prepareStatement("UPDATE cash_cases SET status = ?, reviewer = ?, updated_at_ms = MAX(updated_at_ms + 1, ?) WHERE case_id = ?")) {
            update.setString(1, action.equals("RELEASE") ? "DISMISSED" : "RESOLVED"); update.setString(2, actor);
            update.setLong(3, now); update.setLong(4, id); update.executeUpdate();
        }
        event(id, actor, action, reason + (recipient == null ? "" : " [recipient=" + recipient + ", operation=" + operation + "]"), now);
        try (var insert = db.prepareStatement("INSERT INTO cash_resolutions(operation_id, case_id, payload_hash) VALUES (?, ?, ?)")) {
            insert.setBytes(1, MoneySql.uuidBytes(operation)); insert.setLong(2, id); insert.setBytes(3, payload); insert.executeUpdate();
        }
        return new CashResult(CashResult.State.COMPLETED, "");
    }

    private void event(long id, String actor, String action, String detail, long now) throws SQLException {
        try (var insert = db.prepareStatement("INSERT INTO cash_case_events(case_id, actor, action, detail, created_at_ms) VALUES (?, ?, ?, ?, ?)")) {
            insert.setLong(1, id); insert.setString(2, actor); insert.setString(3, action); insert.setString(4, detail); insert.setLong(5, now); insert.executeUpdate();
        }
    }

    private MoneyTransactionResult post(CashPlan plan, boolean withdrawal, long now) throws SQLException {
        return money.post(new MoneyTransactionRequest(plan.operation(),
                withdrawal ? MoneyOperationType.DEBIT_TO_SYSTEM : MoneyOperationType.CREDIT_FROM_SYSTEM,
                withdrawal ? MoneyTransactionReason.CASH_WITHDRAWAL : MoneyTransactionReason.CASH_DEPOSIT,
                List.of(new LedgerPosting(new PlayerMoneyAccount(plan.player()), withdrawal ? LedgerDirection.DEBIT : LedgerDirection.CREDIT,
                                MoneyAmount.ofCents(plan.valueCents())),
                        new LedgerPosting(MoneySystemAccount.CASH_BACKING, withdrawal ? LedgerDirection.CREDIT : LedgerDirection.DEBIT,
                                MoneyAmount.ofCents(plan.valueCents()))), MoneyMetadata.of(Map.of("module", "bank"))), now);
    }

    private static CashPlan decode(byte[] bytes, byte[] expectedHash) throws SQLException {
        if (!MessageDigest.isEqual(CashToken.sha256(bytes), expectedHash)) throw new SQLException("Cash plan hash mismatch");
        try { return CashPlan.decode(bytes); } catch (IOException exception) { throw new SQLException("Invalid cash plan", exception); }
    }

    static List<String> integrity(Connection db) throws SQLException {
        List<String> failures = new ArrayList<>();
        Map<UUID, CashPlan> plans = new HashMap<>();
        Map<UUID, String> states = new HashMap<>();
        try (var query = db.createStatement(); var rows = query.executeQuery("SELECT * FROM cash_operations")) {
            while (rows.next()) {
                UUID operation = MoneySql.uuid(rows.getBytes("operation_id"));
                CashPlan plan = decode(rows.getBytes("plan_bytes"), rows.getBytes("plan_hash"));
                if (!operation.equals(plan.operation()) || !MoneySql.uuid(rows.getBytes("player_uuid")).equals(plan.player())
                        || !rows.getString("kind").equals(plan.kind().name())) failures.add("Cash operation identity mismatch");
                plans.put(operation, plan); states.put(operation, rows.getString("state"));
            }
        }
        Map<UUID, CashToken> expected = new HashMap<>();
        Map<UUID, UUID> expectedConsumption = new HashMap<>();
        for (var entry : plans.entrySet()) if (!states.get(entry.getKey()).equals("REJECTED")) {
            for (var token : entry.getValue().outputs()) if (expected.put(token.serial(), token) != null) failures.add("Cash serial issued twice");
            for (var token : entry.getValue().inputs()) if (expectedConsumption.put(token.serial(), entry.getKey()) != null) failures.add("Cash serial consumed twice");
        }
        java.math.BigInteger backing = java.math.BigInteger.ZERO;
        try (var query = db.createStatement(); var rows = query.executeQuery("SELECT * FROM cash_tokens")) {
            while (rows.next()) {
                UUID serial = MoneySql.uuid(rows.getBytes("serial"));
                CashToken token = expected.remove(serial);
                UUID issuer = MoneySql.uuid(rows.getBytes("issued_by"));
                String state = rows.getString("state");
                if (token == null || token.denominationCents() != rows.getLong("denomination_cents")
                        || token.bills() != rows.getInt("bills")
                        || !MessageDigest.isEqual(token.authenticationHash(), rows.getBytes("authentication_hash"))
                        || !plans.containsKey(issuer) || !plans.get(issuer).outputs().contains(token)) {
                    failures.add("Cash token differs from issuance proof");
                    continue;
                }
                if (!state.equals("SPENT")) backing = backing.add(java.math.BigInteger.valueOf(token.valueCents()));
                byte[] consumed = rows.getBytes("consumed_by");
                UUID expectedConsumer = expectedConsumption.remove(serial);
                if (!Objects.equals(expectedConsumer, consumed == null ? null : MoneySql.uuid(consumed))) failures.add("Cash input reservation is missing or mismatched");
                if (consumed != null) {
                    UUID operation = MoneySql.uuid(consumed); CashPlan plan = plans.get(operation);
                    if (plan == null || !plan.inputs().contains(token) || states.get(operation).equals("REJECTED")
                            || (state.equals("RESERVED") && ((plan.kind() != CashPlan.Kind.DEPOSIT && plan.kind() != CashPlan.Kind.CHECKOUT) || !states.get(operation).equals("PREPARED")))) {
                        failures.add("Cash consumption differs from operation proof");
                    }
                } else if (state.equals("SPENT") || state.equals("RESERVED")) failures.add("Consumed cash lacks operation");
                if (state.equals("ISSUED") && !states.get(issuer).equals("PREPARED")) failures.add("Issued cash lacks pending delivery");
                if (state.equals("ACTIVE") && !states.get(issuer).equals("COMPLETED")) failures.add("Active cash lacks completed delivery");
            }
        }
        if (!expected.isEmpty()) failures.add("Cash issuance has missing tokens");
        if (!expectedConsumption.isEmpty()) failures.add("Cash input refers to a missing token");
        try (var query = db.createStatement(); var rows = query.executeQuery("""
                SELECT balance_cents FROM money_balance_projection p JOIN money_accounts a USING(account_id)
                WHERE a.system_code = 'cash_backing'
                """)) {
            if (!rows.next() || !backing.equals(java.math.BigInteger.valueOf(rows.getLong(1)))) failures.add("Cash backing does not equal outstanding claims");
        }
        for (var entry : plans.entrySet()) {
            CashPlan plan = entry.getValue(); String state = states.get(entry.getKey());
            long expectedDelta = state.equals("REJECTED") || plan.kind() == CashPlan.Kind.REBUNDLE ? 0
                    : plan.kind() == CashPlan.Kind.WITHDRAW ? plan.valueCents()
                    : state.equals("COMPLETED") ? -plan.valueCents() : 0;
            try (var query = db.prepareStatement("""
                    SELECT COALESCE(SUM(e.delta_cents), 0) FROM money_ledger_entries e
                    JOIN money_accounts a USING(account_id) WHERE e.operation_id = ? AND a.system_code = 'cash_backing'
                    """)) {
                query.setBytes(1, MoneySql.uuidBytes(plan.operation()));
                try (var rows = query.executeQuery()) { rows.next(); if (rows.getLong(1) != expectedDelta) failures.add("Cash operation lacks exact backing posting"); }
            }
            try (var query = db.prepareStatement("""
                    SELECT COALESCE(SUM(e.delta_cents), 0) FROM money_ledger_entries e
                    JOIN money_accounts a USING(account_id) WHERE e.operation_id = ? AND a.player_uuid = ?
                    """)) {
                query.setBytes(1, MoneySql.uuidBytes(plan.operation())); query.setBytes(2, MoneySql.uuidBytes(plan.player()));
                try (var rows = query.executeQuery()) { rows.next(); if (rows.getLong(1) != -expectedDelta) failures.add("Cash operation lacks exact player posting"); }
            }
        }
        return failures.stream().distinct().toList();
    }
    private static CashResult rejected(String code) { return new CashResult(CashResult.State.REJECTED, code); }
}
