package com.shotzok.economy.money.persistence;

import java.util.List;

/** Additive bank metadata; all monetary value continues to live in the Money ledger. */
final class BankSchema {
    private BankSchema() { }

    static MoneySchemaMigration stackMigration() {
        return new MoneySchemaMigration(11, "cash-stack-review-members", false, List.of(
                "CREATE TABLE cash_case_members (case_id INTEGER NOT NULL REFERENCES cash_cases(case_id), serial BLOB NOT NULL REFERENCES cash_tokens(serial), PRIMARY KEY(case_id, serial)) STRICT",
                "INSERT INTO cash_case_members(case_id, serial) SELECT case_id, serial FROM cash_cases",
                "CREATE INDEX cash_case_members_serial ON cash_case_members(serial)",
                "CREATE TRIGGER cash_case_members_no_update BEFORE UPDATE ON cash_case_members BEGIN SELECT RAISE(ABORT, 'case membership is immutable'); END",
                "CREATE TRIGGER cash_case_members_no_delete BEFORE DELETE ON cash_case_members BEGIN SELECT RAISE(ABORT, 'case membership is retained'); END"
        ));
    }

    /**
     * Schema 12: a scheduled tax rate that has not started yet may be replaced. Only the
     * newest policy, never the first one, and only while no account has accrued up to its
     * effective time; everything already effective stays append-only.
     */
    static MoneySchemaMigration pendingPolicyMigration() {
        return new MoneySchemaMigration(12, "bank-tax-pending-policy-replacement", false, List.of(
                "DROP TRIGGER bank_tax_policies_no_delete",
                """
                CREATE TRIGGER bank_tax_policies_pending_delete_only BEFORE DELETE ON bank_tax_policies
                WHEN OLD.effective_at_ms <> (SELECT MAX(effective_at_ms) FROM bank_tax_policies)
                  OR OLD.effective_at_ms = (SELECT MIN(effective_at_ms) FROM bank_tax_policies)
                  OR OLD.effective_at_ms <= (SELECT COALESCE(MAX(accrued_at_ms), -1) FROM bank_tax_accounts)
                BEGIN SELECT RAISE(ABORT, 'bank tax policies are append-only once effective'); END
                """));
    }

    static MoneySchemaMigration migration() {
        return new MoneySchemaMigration(10, "bank-cash-and-tax", false, List.of(
                """
                INSERT INTO money_accounts(account_key, kind, system_code, system_policy, created_at_ms)
                VALUES ('system:bank_tax_sink', 'SYSTEM', 'bank_tax_sink', 'SINK_ONLY', 0),
                       ('system:cash_backing', 'SYSTEM', 'cash_backing', 'BIDIRECTIONAL', 0),
                       ('system:payment_tax_sink', 'SYSTEM', 'payment_tax_sink', 'SINK_ONLY', 0)
                """,
                """
                INSERT INTO money_balance_projection(account_id, balance_cents, revision, updated_at_ms)
                SELECT account_id, 0, 0, 0 FROM money_accounts
                WHERE system_code IN ('bank_tax_sink', 'cash_backing', 'payment_tax_sink')
                """,
                """
                CREATE TABLE bank_tax_policies (
                    effective_at_ms INTEGER PRIMARY KEY CHECK(effective_at_ms >= 0),
                    daily_basis_points INTEGER NOT NULL CHECK(daily_basis_points BETWEEN 0 AND 10000)
                ) STRICT
                """,
                """
                CREATE TRIGGER bank_tax_policies_no_update BEFORE UPDATE ON bank_tax_policies
                BEGIN SELECT RAISE(ABORT, 'bank tax policies are immutable'); END
                """,
                """
                CREATE TRIGGER bank_tax_policies_no_delete BEFORE DELETE ON bank_tax_policies
                BEGIN SELECT RAISE(ABORT, 'bank tax policies are append-only'); END
                """,
                """
                CREATE TABLE bank_tax_accounts (
                    player_uuid BLOB PRIMARY KEY REFERENCES money_accounts(player_uuid) CHECK(length(player_uuid) = 16),
                    accrued_at_ms INTEGER NOT NULL CHECK(accrued_at_ms >= 0),
                    accrual_numerator TEXT NOT NULL CHECK(length(accrual_numerator) BETWEEN 1 AND 32)
                ) STRICT
                """,
                """
                CREATE TRIGGER bank_tax_accounts_monotonic BEFORE UPDATE ON bank_tax_accounts
                WHEN NEW.player_uuid <> OLD.player_uuid OR NEW.accrued_at_ms < OLD.accrued_at_ms
                BEGIN SELECT RAISE(ABORT, 'bank accrual cannot move backwards'); END
                """,
                """
                CREATE TRIGGER bank_tax_accounts_no_delete BEFORE DELETE ON bank_tax_accounts
                BEGIN SELECT RAISE(ABORT, 'bank accrual cannot be discarded'); END
                """,
                """
                CREATE TABLE cash_operations (
                    operation_id BLOB PRIMARY KEY CHECK(length(operation_id) = 16),
                    player_uuid BLOB NOT NULL CHECK(length(player_uuid) = 16),
                    kind TEXT NOT NULL CHECK(kind IN ('WITHDRAW','DEPOSIT','REBUNDLE','REISSUE','CHECKOUT')),
                    state TEXT NOT NULL CHECK(state IN ('PREPARED','COMPLETED','REJECTED')),
                    failure_code TEXT NOT NULL CHECK(length(failure_code) <= 96),
                    plan_bytes BLOB NOT NULL CHECK(length(plan_bytes) BETWEEN 1 AND 8421376),
                    plan_hash BLOB NOT NULL CHECK(length(plan_hash) = 32),
                    created_at_ms INTEGER NOT NULL CHECK(created_at_ms >= 0)
                ) STRICT
                """,
                """
                CREATE UNIQUE INDEX cash_one_pending_operation ON cash_operations(player_uuid) WHERE state = 'PREPARED'
                """,
                """
                CREATE TABLE cash_tokens (
                    serial BLOB PRIMARY KEY CHECK(length(serial) = 16),
                    denomination_cents INTEGER NOT NULL CHECK(denomination_cents > 0),
                    bills INTEGER NOT NULL CHECK(bills BETWEEN 1 AND 64),
                    authentication_hash BLOB NOT NULL CHECK(length(authentication_hash) = 32),
                    issued_by BLOB NOT NULL REFERENCES cash_operations(operation_id),
                    consumed_by BLOB REFERENCES cash_operations(operation_id),
                    state TEXT NOT NULL CHECK(state IN ('ISSUED','ACTIVE','RESERVED','SPENT')),
                    frozen INTEGER NOT NULL DEFAULT 0 CHECK(frozen IN (0,1))
                ) STRICT
                """,
                """
                CREATE TABLE cash_cases (
                    case_id INTEGER PRIMARY KEY,
                    serial BLOB NOT NULL UNIQUE REFERENCES cash_tokens(serial),
                    status TEXT NOT NULL CHECK(status IN ('OPEN','INVESTIGATING','RESOLVED','DISMISSED')),
                    reviewer TEXT NOT NULL DEFAULT '' CHECK(length(reviewer) <= 64),
                    created_at_ms INTEGER NOT NULL CHECK(created_at_ms >= 0),
                    updated_at_ms INTEGER NOT NULL CHECK(updated_at_ms >= created_at_ms)
                ) STRICT
                """,
                """
                CREATE TABLE cash_case_events (
                    event_id INTEGER PRIMARY KEY,
                    case_id INTEGER NOT NULL REFERENCES cash_cases(case_id),
                    actor TEXT NOT NULL CHECK(length(actor) BETWEEN 1 AND 64),
                    action TEXT NOT NULL CHECK(length(action) BETWEEN 1 AND 32),
                    detail TEXT NOT NULL CHECK(length(detail) BETWEEN 1 AND 1024),
                    created_at_ms INTEGER NOT NULL CHECK(created_at_ms >= 0)
                ) STRICT
                """,
                """
                CREATE TABLE cash_case_notifications (
                    case_id INTEGER PRIMARY KEY REFERENCES cash_cases(case_id),
                    notified_at_ms INTEGER NOT NULL CHECK(notified_at_ms >= 0)
                ) STRICT
                """,
                """
                CREATE TABLE cash_resolutions (
                    operation_id BLOB PRIMARY KEY CHECK(length(operation_id) = 16),
                    case_id INTEGER NOT NULL REFERENCES cash_cases(case_id),
                    payload_hash BLOB NOT NULL CHECK(length(payload_hash) = 32)
                ) STRICT
                """,
                """
                CREATE TRIGGER cash_resolutions_no_update BEFORE UPDATE ON cash_resolutions
                BEGIN SELECT RAISE(ABORT, 'cash resolutions are immutable'); END
                """,
                """
                CREATE TRIGGER cash_resolutions_no_delete BEFORE DELETE ON cash_resolutions
                BEGIN SELECT RAISE(ABORT, 'cash resolutions are retained'); END
                """,
                """
                CREATE TRIGGER cash_tokens_guard BEFORE UPDATE ON cash_tokens
                WHEN NEW.serial <> OLD.serial OR NEW.denomination_cents <> OLD.denomination_cents
                  OR NEW.bills <> OLD.bills OR NEW.authentication_hash <> OLD.authentication_hash
                  OR NEW.issued_by <> OLD.issued_by
                  OR (OLD.consumed_by IS NOT NULL AND NEW.consumed_by IS NOT OLD.consumed_by)
                  OR NOT (NEW.state = OLD.state OR (OLD.state = 'ISSUED' AND NEW.state = 'ACTIVE')
                    OR (OLD.state = 'ACTIVE' AND NEW.state IN ('RESERVED','SPENT'))
                    OR (OLD.state = 'RESERVED' AND NEW.state = 'SPENT'))
                BEGIN SELECT RAISE(ABORT, 'cash identities and consumption are immutable'); END
                """,
                """
                CREATE TRIGGER cash_operations_guard BEFORE UPDATE ON cash_operations
                WHEN NEW.operation_id <> OLD.operation_id OR NEW.player_uuid <> OLD.player_uuid
                  OR NEW.kind <> OLD.kind OR NEW.plan_bytes <> OLD.plan_bytes OR NEW.plan_hash <> OLD.plan_hash
                  OR NEW.created_at_ms <> OLD.created_at_ms OR NEW.failure_code <> OLD.failure_code
                  OR OLD.state <> 'PREPARED' OR NEW.state <> 'COMPLETED'
                BEGIN SELECT RAISE(ABORT, 'cash operations complete once'); END
                """,
                """
                CREATE TRIGGER cash_operations_no_delete BEFORE DELETE ON cash_operations
                BEGIN SELECT RAISE(ABORT, 'cash operations are append-only'); END
                """,
                """
                CREATE TRIGGER cash_tokens_no_delete BEFORE DELETE ON cash_tokens
                BEGIN SELECT RAISE(ABORT, 'cash identities are append-only'); END
                """,
                """
                CREATE TRIGGER cash_cases_no_delete BEFORE DELETE ON cash_cases
                BEGIN SELECT RAISE(ABORT, 'cash cases are retained'); END
                """,
                """
                CREATE TRIGGER cash_case_events_no_update BEFORE UPDATE ON cash_case_events
                BEGIN SELECT RAISE(ABORT, 'cash audit events are immutable'); END
                """,
                """
                CREATE TRIGGER cash_case_events_no_delete BEFORE DELETE ON cash_case_events
                BEGIN SELECT RAISE(ABORT, 'cash audit events are append-only'); END
                """
        ));
    }
}
