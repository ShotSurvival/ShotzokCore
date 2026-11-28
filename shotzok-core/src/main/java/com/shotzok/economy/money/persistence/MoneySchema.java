package com.shotzok.economy.money.persistence;

import com.shotzok.economy.money.MoneyAmount;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class MoneySchema {
    static final int APPLICATION_ID = 0x534D4E59;
    static final int LATEST_VERSION = 12;
    private static final Pattern SCHEMA_OBJECT = Pattern.compile(
            "(?is)^CREATE\\s+(?:UNIQUE\\s+)?(TABLE|INDEX|TRIGGER)\\s+([a-z0-9_]+)\\b");
    /** A plain DROP in an additive migration removes that object from the expected schema. */
    private static final Pattern DROPPED_OBJECT = Pattern.compile(
            "(?is)^DROP\\s+(?:TABLE|INDEX|TRIGGER)\\s+([a-z0-9_]+)\\s*$");

    private MoneySchema() {
    }

    static List<MoneySchemaMigration> migrations() {
        long hardMaximum = MoneyAmount.HARD_MAX_CENTS;
        List<MoneySchemaMigration> previous = List.of(new MoneySchemaMigration(1, "initial-double-entry-ledger", false, List.of(
                """
                CREATE TABLE money_schema_migrations (
                    version INTEGER PRIMARY KEY CHECK(typeof(version) = 'integer' AND version > 0),
                    name TEXT NOT NULL UNIQUE CHECK(length(name) BETWEEN 1 AND 96),
                    checksum_sha256 BLOB NOT NULL CHECK(length(checksum_sha256) = 32),
                    applied_at_ms INTEGER NOT NULL CHECK(typeof(applied_at_ms) = 'integer' AND applied_at_ms >= 0)
                ) STRICT
                """,
                """
                CREATE TABLE money_accounts (
                    account_id INTEGER PRIMARY KEY,
                    account_key TEXT NOT NULL UNIQUE CHECK(length(account_key) BETWEEN 1 AND 80),
                    kind TEXT NOT NULL CHECK(kind IN ('PLAYER', 'SYSTEM')),
                    player_uuid BLOB UNIQUE CHECK(player_uuid IS NULL OR length(player_uuid) = 16),
                    system_code TEXT UNIQUE CHECK(system_code IS NULL OR length(system_code) BETWEEN 1 AND 48),
                    system_policy TEXT CHECK(system_policy IS NULL OR system_policy IN ('SOURCE_ONLY', 'SINK_ONLY', 'BIDIRECTIONAL')),
                    state TEXT NOT NULL DEFAULT 'ACTIVE' CHECK(state IN ('ACTIVE', 'BLOCKED')),
                    blocked_reason TEXT CHECK(blocked_reason IS NULL OR length(blocked_reason) <= 256),
                    created_at_ms INTEGER NOT NULL CHECK(typeof(created_at_ms) = 'integer' AND created_at_ms >= 0),
                    CHECK(
                        (state = 'ACTIVE' AND blocked_reason IS NULL)
                        OR
                        (state = 'BLOCKED' AND blocked_reason IS NOT NULL AND length(blocked_reason) > 0)
                    ),
                    CHECK(
                        (kind = 'PLAYER' AND player_uuid IS NOT NULL AND system_code IS NULL AND system_policy IS NULL)
                        OR
                        (kind = 'SYSTEM' AND player_uuid IS NULL AND system_code IS NOT NULL AND system_policy IS NOT NULL)
                    )
                ) STRICT
                """,
                String.format(Locale.ROOT, """
                CREATE TABLE money_balance_projection (
                    account_id INTEGER PRIMARY KEY REFERENCES money_accounts(account_id) ON DELETE RESTRICT,
                    balance_cents INTEGER NOT NULL
                        CHECK(typeof(balance_cents) = 'integer'
                            AND balance_cents BETWEEN -%1$d AND %1$d),
                    revision INTEGER NOT NULL DEFAULT 0 CHECK(typeof(revision) = 'integer' AND revision >= 0),
                    last_operation_id BLOB CHECK(last_operation_id IS NULL OR length(last_operation_id) = 16),
                    updated_at_ms INTEGER NOT NULL CHECK(typeof(updated_at_ms) = 'integer' AND updated_at_ms >= 0)
                ) STRICT
                """, hardMaximum),
                """
                CREATE TABLE money_transactions (
                    transaction_sequence INTEGER PRIMARY KEY,
                    operation_id BLOB NOT NULL UNIQUE CHECK(length(operation_id) = 16),
                    payload_hash BLOB NOT NULL CHECK(length(payload_hash) = 32),
                    payload_canonical BLOB NOT NULL CHECK(length(payload_canonical) > 0),
                    operation_type TEXT NOT NULL CHECK(length(operation_type) BETWEEN 1 AND 48),
                    reason_code TEXT NOT NULL CHECK(length(reason_code) BETWEEN 1 AND 64),
                    state TEXT NOT NULL CHECK(state IN ('BUILDING', 'POSTED', 'REJECTED')),
                    result_code TEXT CHECK(result_code IS NULL OR length(result_code) BETWEEN 1 AND 64),
                    failure_code TEXT CHECK(failure_code IS NULL OR length(failure_code) BETWEEN 1 AND 96),
                    failure_detail TEXT CHECK(failure_detail IS NULL OR length(failure_detail) <= 256),
                    expected_entry_count INTEGER NOT NULL
                        CHECK(typeof(expected_entry_count) = 'integer' AND expected_entry_count BETWEEN 0 AND 64),
                    metadata_count INTEGER NOT NULL
                        CHECK(typeof(metadata_count) = 'integer' AND metadata_count BETWEEN 0 AND 32),
                    created_at_ms INTEGER NOT NULL CHECK(typeof(created_at_ms) = 'integer' AND created_at_ms >= 0),
                    decided_at_ms INTEGER CHECK(decided_at_ms IS NULL OR (typeof(decided_at_ms) = 'integer' AND decided_at_ms >= 0)),
                    CHECK(
                        (state = 'BUILDING' AND result_code IS NULL AND decided_at_ms IS NULL)
                        OR
                        (state = 'POSTED' AND result_code = 'APPLIED' AND failure_code IS NULL AND decided_at_ms IS NOT NULL)
                        OR
                        (state = 'REJECTED' AND result_code IS NOT NULL AND result_code <> 'APPLIED' AND decided_at_ms IS NOT NULL)
                    )
                ) STRICT
                """,
                String.format(Locale.ROOT, """
                CREATE TABLE money_transaction_requests (
                    operation_id BLOB NOT NULL REFERENCES money_transactions(operation_id) ON DELETE RESTRICT,
                    ordinal INTEGER NOT NULL CHECK(typeof(ordinal) = 'integer' AND ordinal >= 0),
                    account_key TEXT NOT NULL CHECK(length(account_key) BETWEEN 1 AND 80),
                    kind TEXT NOT NULL CHECK(kind IN ('PLAYER', 'SYSTEM')),
                    player_uuid BLOB CHECK(player_uuid IS NULL OR length(player_uuid) = 16),
                    system_code TEXT CHECK(system_code IS NULL OR length(system_code) BETWEEN 1 AND 48),
                    direction TEXT NOT NULL CHECK(direction IN ('DEBIT', 'CREDIT')),
                    amount_cents INTEGER NOT NULL
                        CHECK(typeof(amount_cents) = 'integer'
                            AND amount_cents BETWEEN 0 AND %d),
                    PRIMARY KEY(operation_id, ordinal),
                    CHECK(
                        (kind = 'PLAYER' AND player_uuid IS NOT NULL AND system_code IS NULL)
                        OR
                        (kind = 'SYSTEM' AND player_uuid IS NULL AND system_code IS NOT NULL)
                    )
                ) STRICT
                """, hardMaximum),
                """
                CREATE TABLE money_transaction_metadata (
                    operation_id BLOB NOT NULL REFERENCES money_transactions(operation_id) ON DELETE RESTRICT,
                    metadata_key TEXT NOT NULL CHECK(length(metadata_key) BETWEEN 1 AND 64),
                    metadata_value TEXT NOT NULL CHECK(length(metadata_value) <= 512),
                    PRIMARY KEY(operation_id, metadata_key)
                ) STRICT
                """,
                String.format(Locale.ROOT, """
                CREATE TABLE money_ledger_entries (
                    operation_id BLOB NOT NULL REFERENCES money_transactions(operation_id) ON DELETE RESTRICT,
                    ordinal INTEGER NOT NULL CHECK(typeof(ordinal) = 'integer' AND ordinal >= 0),
                    account_id INTEGER NOT NULL REFERENCES money_accounts(account_id) ON DELETE RESTRICT,
                    delta_cents INTEGER NOT NULL
                        CHECK(typeof(delta_cents) = 'integer'
                            AND delta_cents <> 0
                            AND delta_cents BETWEEN -%1$d AND %1$d),
                    balance_after_cents INTEGER NOT NULL
                        CHECK(typeof(balance_after_cents) = 'integer'
                            AND balance_after_cents BETWEEN -%1$d AND %1$d),
                    PRIMARY KEY(operation_id, ordinal),
                    UNIQUE(operation_id, account_id)
                ) STRICT
                """, hardMaximum),
                """
                CREATE TABLE money_transaction_attempts (
                    attempt_sequence INTEGER PRIMARY KEY,
                    operation_id BLOB NOT NULL
                        REFERENCES money_transactions(operation_id) ON DELETE RESTRICT
                        CHECK(length(operation_id) = 16),
                    attempted_at_ms INTEGER NOT NULL CHECK(typeof(attempted_at_ms) = 'integer' AND attempted_at_ms >= 0),
                    payload_hash BLOB NOT NULL CHECK(length(payload_hash) = 32),
                    result_code TEXT NOT NULL CHECK(length(result_code) BETWEEN 1 AND 64),
                    matched_existing INTEGER NOT NULL CHECK(matched_existing IN (0, 1)),
                    failure_code TEXT CHECK(failure_code IS NULL OR length(failure_code) BETWEEN 1 AND 96)
                ) STRICT
                """,
                """
                CREATE TABLE money_audit_metadata (
                    metadata_key TEXT PRIMARY KEY CHECK(length(metadata_key) BETWEEN 1 AND 64),
                    metadata_value TEXT NOT NULL CHECK(length(metadata_value) BETWEEN 1 AND 256),
                    updated_at_ms INTEGER NOT NULL CHECK(typeof(updated_at_ms) = 'integer' AND updated_at_ms >= 0)
                ) STRICT
                """,
                """
                CREATE TABLE money_integrity_history (
                    check_sequence INTEGER PRIMARY KEY,
                    checked_at_ms INTEGER NOT NULL CHECK(typeof(checked_at_ms) = 'integer' AND checked_at_ms >= 0),
                    check_type TEXT NOT NULL CHECK(check_type IN ('STARTUP', 'RECONCILIATION')),
                    status TEXT NOT NULL CHECK(status IN ('HEALTHY', 'CORRUPT')),
                    account_count INTEGER NOT NULL CHECK(typeof(account_count) = 'integer' AND account_count >= 0),
                    transaction_count INTEGER NOT NULL CHECK(typeof(transaction_count) = 'integer' AND transaction_count >= 0),
                    ledger_entry_count INTEGER NOT NULL CHECK(typeof(ledger_entry_count) = 'integer' AND ledger_entry_count >= 0),
                    mismatch_count INTEGER NOT NULL CHECK(typeof(mismatch_count) = 'integer' AND mismatch_count >= 0),
                    summary TEXT NOT NULL CHECK(length(summary) <= 512)
                ) STRICT
                """,
                "CREATE INDEX money_ledger_account_history_idx ON money_ledger_entries(account_id, operation_id)",
                "CREATE INDEX money_transactions_decided_idx ON money_transactions(decided_at_ms DESC, operation_id)",
                "CREATE INDEX money_transactions_type_idx ON money_transactions(operation_type, decided_at_ms DESC)",
                "CREATE INDEX money_attempts_operation_idx ON money_transaction_attempts(operation_id, attempt_sequence)",
                """
                CREATE TRIGGER money_accounts_identity_immutable
                BEFORE UPDATE OF account_key, kind, player_uuid, system_code, system_policy ON money_accounts
                BEGIN
                    SELECT RAISE(ABORT, 'money account identity is immutable');
                END
                """,
                """
                CREATE TRIGGER money_accounts_no_delete
                BEFORE DELETE ON money_accounts
                BEGIN
                    SELECT RAISE(ABORT, 'money accounts are append-only');
                END
                """,
                """
                CREATE TRIGGER money_transactions_terminal_update_guard
                BEFORE UPDATE ON money_transactions
                BEGIN
                    SELECT CASE WHEN OLD.state <> 'BUILDING'
                        THEN RAISE(ABORT, 'terminal money transaction is immutable') END;
                    SELECT CASE WHEN NEW.operation_id <> OLD.operation_id
                            OR NEW.transaction_sequence <> OLD.transaction_sequence
                            OR NEW.payload_hash <> OLD.payload_hash
                            OR NEW.payload_canonical <> OLD.payload_canonical
                            OR NEW.operation_type <> OLD.operation_type
                            OR NEW.reason_code <> OLD.reason_code
                            OR NEW.expected_entry_count <> OLD.expected_entry_count
                            OR NEW.metadata_count <> OLD.metadata_count
                            OR NEW.created_at_ms <> OLD.created_at_ms
                        THEN RAISE(ABORT, 'money transaction payload is immutable') END;
                    SELECT CASE WHEN NEW.state NOT IN ('POSTED', 'REJECTED')
                        THEN RAISE(ABORT, 'invalid money transaction transition') END;
                END
                """,
                """
                CREATE TRIGGER money_transactions_posted_invariant
                BEFORE UPDATE OF state ON money_transactions
                WHEN NEW.state = 'POSTED'
                BEGIN
                    SELECT CASE WHEN
                        (SELECT COUNT(*) FROM money_transaction_requests WHERE operation_id = NEW.operation_id)
                            <> NEW.expected_entry_count
                        OR
                        (SELECT COUNT(*) FROM money_transaction_metadata WHERE operation_id = NEW.operation_id)
                            <> NEW.metadata_count
                        OR
                        (SELECT COUNT(*) FROM money_ledger_entries WHERE operation_id = NEW.operation_id)
                            <> NEW.expected_entry_count
                        OR
                        (SELECT COUNT(DISTINCT account_id) FROM money_ledger_entries WHERE operation_id = NEW.operation_id)
                            <> NEW.expected_entry_count
                        OR
                        COALESCE((SELECT SUM(delta_cents) FROM money_ledger_entries WHERE operation_id = NEW.operation_id), 1)
                            <> 0
                        THEN RAISE(ABORT, 'unbalanced money transaction') END;
                END
                """,
                """
                CREATE TRIGGER money_transactions_rejected_invariant
                BEFORE UPDATE OF state ON money_transactions
                WHEN NEW.state = 'REJECTED'
                BEGIN
                    SELECT CASE WHEN
                        (SELECT COUNT(*) FROM money_transaction_requests WHERE operation_id = NEW.operation_id)
                            <> NEW.expected_entry_count
                        OR
                        (SELECT COUNT(*) FROM money_transaction_metadata WHERE operation_id = NEW.operation_id)
                            <> NEW.metadata_count
                        OR
                        (SELECT COUNT(*) FROM money_ledger_entries WHERE operation_id = NEW.operation_id) <> 0
                        THEN RAISE(ABORT, 'rejected money transaction payload is incomplete') END;
                END
                """,
                """
                CREATE TRIGGER money_transactions_no_delete
                BEFORE DELETE ON money_transactions
                BEGIN
                    SELECT RAISE(ABORT, 'money transactions are append-only');
                END
                """,
                """
                CREATE TRIGGER money_requests_immutable_update
                BEFORE UPDATE ON money_transaction_requests
                BEGIN
                    SELECT RAISE(ABORT, 'money request postings are immutable');
                END
                """,
                """
                CREATE TRIGGER money_requests_insert_guard
                BEFORE INSERT ON money_transaction_requests
                BEGIN
                    SELECT CASE WHEN
                        (SELECT state FROM money_transactions WHERE operation_id = NEW.operation_id) <> 'BUILDING'
                        THEN RAISE(ABORT, 'money request requires a building transaction') END;
                    SELECT CASE WHEN
                        (SELECT COUNT(*) FROM money_transaction_requests WHERE operation_id = NEW.operation_id)
                            >= (SELECT expected_entry_count FROM money_transactions WHERE operation_id = NEW.operation_id)
                        THEN RAISE(ABORT, 'too many money request postings') END;
                END
                """,
                """
                CREATE TRIGGER money_requests_no_delete
                BEFORE DELETE ON money_transaction_requests
                BEGIN
                    SELECT RAISE(ABORT, 'money request postings are append-only');
                END
                """,
                """
                CREATE TRIGGER money_metadata_immutable_update
                BEFORE UPDATE ON money_transaction_metadata
                BEGIN
                    SELECT RAISE(ABORT, 'money transaction metadata is immutable');
                END
                """,
                """
                CREATE TRIGGER money_metadata_insert_guard
                BEFORE INSERT ON money_transaction_metadata
                BEGIN
                    SELECT CASE WHEN
                        (SELECT state FROM money_transactions WHERE operation_id = NEW.operation_id) <> 'BUILDING'
                        THEN RAISE(ABORT, 'money metadata requires a building transaction') END;
                    SELECT CASE WHEN
                        (SELECT COUNT(*) FROM money_transaction_metadata WHERE operation_id = NEW.operation_id)
                            >= (SELECT metadata_count FROM money_transactions WHERE operation_id = NEW.operation_id)
                        THEN RAISE(ABORT, 'too many money metadata entries') END;
                END
                """,
                """
                CREATE TRIGGER money_metadata_no_delete
                BEFORE DELETE ON money_transaction_metadata
                BEGIN
                    SELECT RAISE(ABORT, 'money transaction metadata is append-only');
                END
                """,
                """
                CREATE TRIGGER money_ledger_insert_guard
                BEFORE INSERT ON money_ledger_entries
                BEGIN
                    SELECT CASE WHEN
                        (SELECT state FROM money_transactions WHERE operation_id = NEW.operation_id) <> 'BUILDING'
                        THEN RAISE(ABORT, 'ledger entry requires a building transaction') END;
                    SELECT CASE WHEN NOT EXISTS (
                        SELECT 1
                        FROM money_transaction_requests request
                        JOIN money_accounts account ON account.account_key = request.account_key
                        WHERE request.operation_id = NEW.operation_id
                          AND request.ordinal = NEW.ordinal
                          AND account.account_id = NEW.account_id
                          AND NEW.delta_cents = CASE request.direction
                              WHEN 'CREDIT' THEN request.amount_cents
                              ELSE -request.amount_cents
                          END
                    ) THEN RAISE(ABORT, 'ledger entry does not match immutable request') END;
                    SELECT CASE WHEN
                        (SELECT state FROM money_accounts WHERE account_id = NEW.account_id) <> 'ACTIVE'
                        THEN RAISE(ABORT, 'money account is blocked') END;
                    SELECT CASE WHEN typeof(
                        (SELECT balance_cents FROM money_balance_projection WHERE account_id = NEW.account_id)
                        + NEW.delta_cents
                    ) <> 'integer' THEN RAISE(ABORT, 'money balance overflow') END;
                    SELECT CASE WHEN NEW.balance_after_cents <> (
                        SELECT balance_cents + NEW.delta_cents
                        FROM money_balance_projection
                        WHERE account_id = NEW.account_id
                    ) THEN RAISE(ABORT, 'money projection mismatch') END;
                    SELECT CASE WHEN
                        (SELECT kind FROM money_accounts WHERE account_id = NEW.account_id) = 'PLAYER'
                        AND NEW.balance_after_cents < 0
                        THEN RAISE(ABORT, 'player money balance cannot be negative') END;
                    SELECT CASE WHEN
                        (SELECT system_policy FROM money_accounts WHERE account_id = NEW.account_id) = 'SOURCE_ONLY'
                        AND NEW.balance_after_cents > 0
                        THEN RAISE(ABORT, 'source account cannot be positive') END;
                    SELECT CASE WHEN
                        (SELECT system_policy FROM money_accounts WHERE account_id = NEW.account_id) = 'SINK_ONLY'
                        AND NEW.balance_after_cents < 0
                        THEN RAISE(ABORT, 'sink account cannot be negative') END;
                END
                """,
                """
                CREATE TRIGGER money_ledger_apply_projection
                AFTER INSERT ON money_ledger_entries
                BEGIN
                    UPDATE money_balance_projection
                    SET balance_cents = NEW.balance_after_cents,
                        revision = revision + 1,
                        last_operation_id = NEW.operation_id,
                        updated_at_ms = (
                            SELECT created_at_ms FROM money_transactions WHERE operation_id = NEW.operation_id
                        )
                    WHERE account_id = NEW.account_id;
                    SELECT CASE WHEN changes() <> 1
                        THEN RAISE(ABORT, 'missing money balance projection') END;
                END
                """,
                """
                CREATE TRIGGER money_ledger_immutable_update
                BEFORE UPDATE ON money_ledger_entries
                BEGIN
                    SELECT RAISE(ABORT, 'money ledger entries are immutable');
                END
                """,
                """
                CREATE TRIGGER money_ledger_no_delete
                BEFORE DELETE ON money_ledger_entries
                BEGIN
                    SELECT RAISE(ABORT, 'money ledger entries are append-only');
                END
                """,
                """
                CREATE TRIGGER money_attempts_immutable_update
                BEFORE UPDATE ON money_transaction_attempts
                BEGIN
                    SELECT RAISE(ABORT, 'money transaction attempts are immutable');
                END
                """,
                """
                CREATE TRIGGER money_attempts_no_delete
                BEFORE DELETE ON money_transaction_attempts
                BEGIN
                    SELECT RAISE(ABORT, 'money transaction attempts are append-only');
                END
                """,
                """
                CREATE TRIGGER money_integrity_history_immutable_update
                BEFORE UPDATE ON money_integrity_history
                BEGIN
                    SELECT RAISE(ABORT, 'money integrity history is immutable');
                END
                """,
                """
                CREATE TRIGGER money_integrity_history_no_delete
                BEFORE DELETE ON money_integrity_history
                BEGIN
                    SELECT RAISE(ABORT, 'money integrity history is append-only');
                END
                """,
                """
                CREATE TRIGGER money_audit_metadata_immutable_update
                BEFORE UPDATE ON money_audit_metadata
                BEGIN
                    SELECT RAISE(ABORT, 'money audit metadata is immutable');
                END
                """,
                """
                CREATE TRIGGER money_audit_metadata_no_delete
                BEFORE DELETE ON money_audit_metadata
                BEGIN
                    SELECT RAISE(ABORT, 'money audit metadata is append-only');
                END
                """,
                """
                CREATE TRIGGER money_schema_migrations_immutable_update
                BEFORE UPDATE ON money_schema_migrations
                BEGIN
                    SELECT RAISE(ABORT, 'money schema migration history is immutable');
                END
                """,
                """
                CREATE TRIGGER money_schema_migrations_no_delete
                BEFORE DELETE ON money_schema_migrations
                BEGIN
                    SELECT RAISE(ABORT, 'money schema migration history is append-only');
                END
                """,
                """
                INSERT INTO money_accounts(
                    account_key, kind, system_code, system_policy, created_at_ms
                ) VALUES
                    ('system:sell_source', 'SYSTEM', 'sell_source', 'SOURCE_ONLY', 0),
                    ('system:auction_tax_sink', 'SYSTEM', 'auction_tax_sink', 'SINK_ONLY', 0),
                    ('system:admin_adjustments', 'SYSTEM', 'admin_adjustments', 'BIDIRECTIONAL', 0),
                    ('system:recovery_compensation', 'SYSTEM', 'recovery_compensation', 'BIDIRECTIONAL', 0)
                """,
                """
                INSERT INTO money_balance_projection(account_id, balance_cents, revision, updated_at_ms)
                SELECT account_id, 0, 0, 0 FROM money_accounts
                """,
                """
                INSERT INTO money_audit_metadata(metadata_key, metadata_value, updated_at_ms)
                VALUES
                    ('database_id', lower(hex(randomblob(16))), 0),
                    ('currency_authority', 'ShotzokCore:money', 0),
                    ('start_balance_cents', '0', 0)
                """
        )), new MoneySchemaMigration(2, "sell-item-escrow-saga", false, List.of(
                String.format(Locale.ROOT, """
                CREATE TABLE sell_sagas (
                    sale_sequence INTEGER PRIMARY KEY,
                    sale_id BLOB NOT NULL UNIQUE CHECK(length(sale_id) = 16),
                    receipt_id BLOB NOT NULL UNIQUE CHECK(length(receipt_id) = 16),
                    event_id BLOB NOT NULL UNIQUE CHECK(length(event_id) = 16),
                    money_operation_id BLOB NOT NULL UNIQUE CHECK(length(money_operation_id) = 16),
                    player_uuid BLOB NOT NULL CHECK(length(player_uuid) = 16),
                    request_sha256 BLOB NOT NULL CHECK(length(request_sha256) = 32),
                    item_manifest_sha256 BLOB NOT NULL CHECK(length(item_manifest_sha256) = 32),
                    price_catalog_sha256 TEXT NOT NULL CHECK(length(price_catalog_sha256) = 64),
                    item_count INTEGER NOT NULL CHECK(typeof(item_count) = 'integer' AND item_count BETWEEN 1 AND 53),
                    total_quantity INTEGER NOT NULL CHECK(typeof(total_quantity) = 'integer' AND total_quantity BETWEEN 1 AND 4096),
                    total_cents INTEGER NOT NULL CHECK(typeof(total_cents) = 'integer' AND total_cents BETWEEN 1 AND %d),
                    state TEXT NOT NULL CHECK(state IN (
                        'PREPARED', 'ESCROWED', 'RETURN_PENDING',
                        'COMPLETED', 'CANCELLED', 'RETURNED', 'MANUAL_HOLD'
                    )),
                    revision INTEGER NOT NULL CHECK(typeof(revision) = 'integer' AND revision >= 0),
                    created_at_ms INTEGER NOT NULL CHECK(typeof(created_at_ms) = 'integer' AND created_at_ms >= 0),
                    escrowed_at_ms INTEGER CHECK(escrowed_at_ms IS NULL OR (typeof(escrowed_at_ms) = 'integer' AND escrowed_at_ms >= 0)),
                    terminal_at_ms INTEGER CHECK(terminal_at_ms IS NULL OR (typeof(terminal_at_ms) = 'integer' AND terminal_at_ms >= 0)),
                    failure_code TEXT CHECK(failure_code IS NULL OR length(failure_code) BETWEEN 1 AND 96),
                    CHECK(
                        (state = 'PREPARED' AND escrowed_at_ms IS NULL AND terminal_at_ms IS NULL)
                        OR
                        (state IN ('ESCROWED', 'RETURN_PENDING') AND escrowed_at_ms IS NOT NULL AND terminal_at_ms IS NULL)
                        OR
                        (state IN ('COMPLETED', 'CANCELLED', 'RETURNED', 'MANUAL_HOLD') AND terminal_at_ms IS NOT NULL)
                    ),
                    CHECK(state <> 'COMPLETED' OR failure_code IS NULL)
                ) STRICT
                """, hardMaximum),
                String.format(Locale.ROOT, """
                CREATE TABLE sell_escrow_items (
                    sale_id BLOB NOT NULL REFERENCES sell_sagas(sale_id) ON DELETE RESTRICT,
                    ordinal INTEGER NOT NULL CHECK(typeof(ordinal) = 'integer' AND ordinal BETWEEN 0 AND 52),
                    display_slot INTEGER NOT NULL CHECK(typeof(display_slot) = 'integer' AND display_slot BETWEEN 0 AND 52),
                    source_slot INTEGER NOT NULL CHECK(typeof(source_slot) = 'integer' AND source_slot BETWEEN 0 AND 35),
                    material_key TEXT NOT NULL CHECK(length(material_key) BETWEEN 1 AND 128),
                    quantity INTEGER NOT NULL CHECK(typeof(quantity) = 'integer' AND quantity BETWEEN 1 AND 4096),
                    serialization_version INTEGER NOT NULL CHECK(serialization_version = 1),
                    item_bytes BLOB NOT NULL CHECK(length(item_bytes) BETWEEN 1 AND 1048576),
                    item_sha256 BLOB NOT NULL CHECK(length(item_sha256) = 32),
                    unit_price_cents INTEGER NOT NULL CHECK(typeof(unit_price_cents) = 'integer' AND unit_price_cents BETWEEN 1 AND %1$d),
                    line_total_cents INTEGER NOT NULL CHECK(typeof(line_total_cents) = 'integer' AND line_total_cents BETWEEN 1 AND %1$d),
                    PRIMARY KEY(sale_id, ordinal),
                    UNIQUE(sale_id, display_slot),
                    UNIQUE(sale_id, source_slot),
                    CHECK(unit_price_cents <= %1$d / quantity),
                    CHECK(line_total_cents = unit_price_cents * quantity)
                ) STRICT
                """, hardMaximum),
                """
                CREATE TABLE sell_saga_transitions (
                    transition_sequence INTEGER PRIMARY KEY,
                    sale_id BLOB NOT NULL REFERENCES sell_sagas(sale_id) ON DELETE RESTRICT,
                    revision INTEGER NOT NULL CHECK(typeof(revision) = 'integer' AND revision >= 0),
                    from_state TEXT CHECK(from_state IS NULL OR from_state IN (
                        'PREPARED', 'ESCROWED', 'RETURN_PENDING',
                        'COMPLETED', 'CANCELLED', 'RETURNED', 'MANUAL_HOLD'
                    )),
                    to_state TEXT NOT NULL CHECK(to_state IN (
                        'PREPARED', 'ESCROWED', 'RETURN_PENDING',
                        'COMPLETED', 'CANCELLED', 'RETURNED', 'MANUAL_HOLD'
                    )),
                    cause_code TEXT NOT NULL CHECK(
                        length(cause_code) BETWEEN 1 AND 96
                        AND cause_code NOT GLOB '*[^A-Z0-9_]*'
                    ),
                    proof_sha256 BLOB CHECK(proof_sha256 IS NULL OR length(proof_sha256) = 32),
                    happened_at_ms INTEGER NOT NULL CHECK(typeof(happened_at_ms) = 'integer' AND happened_at_ms >= 0),
                    UNIQUE(sale_id, revision)
                ) STRICT
                """,
                """
                CREATE TABLE sell_saga_attempts (
                    attempt_sequence INTEGER PRIMARY KEY,
                    sale_id BLOB NOT NULL REFERENCES sell_sagas(sale_id) ON DELETE RESTRICT,
                    attempted_at_ms INTEGER NOT NULL CHECK(typeof(attempted_at_ms) = 'integer' AND attempted_at_ms >= 0),
                    request_sha256 BLOB NOT NULL CHECK(length(request_sha256) = 32),
                    result_code TEXT NOT NULL CHECK(
                        length(result_code) BETWEEN 1 AND 64
                        AND result_code NOT GLOB '*[^A-Z0-9_]*'
                    ),
                    matched_existing INTEGER NOT NULL CHECK(matched_existing IN (0, 1)),
                    failure_code TEXT CHECK(
                        failure_code IS NULL OR (
                            length(failure_code) BETWEEN 1 AND 96
                            AND failure_code NOT GLOB '*[^A-Z0-9_]*'
                        )
                    )
                ) STRICT
                """,
                String.format(Locale.ROOT, """
                CREATE TABLE sell_receipts (
                    receipt_sequence INTEGER PRIMARY KEY,
                    receipt_id BLOB NOT NULL UNIQUE CHECK(length(receipt_id) = 16),
                    sale_id BLOB NOT NULL UNIQUE REFERENCES sell_sagas(sale_id) ON DELETE RESTRICT,
                    money_operation_id BLOB NOT NULL UNIQUE REFERENCES money_transactions(operation_id) ON DELETE RESTRICT,
                    player_uuid BLOB NOT NULL CHECK(length(player_uuid) = 16),
                    total_cents INTEGER NOT NULL CHECK(typeof(total_cents) = 'integer' AND total_cents BETWEEN 1 AND %d),
                    item_manifest_sha256 BLOB NOT NULL CHECK(length(item_manifest_sha256) = 32),
                    price_catalog_sha256 TEXT NOT NULL CHECK(length(price_catalog_sha256) = 64),
                    receipt_canonical BLOB NOT NULL CHECK(length(receipt_canonical) BETWEEN 1 AND 65536),
                    receipt_sha256 BLOB NOT NULL CHECK(length(receipt_sha256) = 32),
                    completed_at_ms INTEGER NOT NULL CHECK(typeof(completed_at_ms) = 'integer' AND completed_at_ms >= 0)
                ) STRICT
                """, hardMaximum),
                """
                CREATE TABLE sell_outbox (
                    outbox_sequence INTEGER PRIMARY KEY,
                    event_id BLOB NOT NULL UNIQUE CHECK(length(event_id) = 16),
                    sale_id BLOB NOT NULL UNIQUE REFERENCES sell_sagas(sale_id) ON DELETE RESTRICT,
                    receipt_id BLOB NOT NULL UNIQUE REFERENCES sell_receipts(receipt_id) ON DELETE RESTRICT,
                    player_uuid BLOB NOT NULL CHECK(length(player_uuid) = 16),
                    payload_version INTEGER NOT NULL CHECK(payload_version = 1),
                    payload_canonical BLOB NOT NULL CHECK(length(payload_canonical) BETWEEN 1 AND 65536),
                    payload_sha256 BLOB NOT NULL CHECK(length(payload_sha256) = 32),
                    created_at_ms INTEGER NOT NULL CHECK(typeof(created_at_ms) = 'integer' AND created_at_ms >= 0)
                ) STRICT
                """,
                """
                CREATE UNIQUE INDEX sell_one_active_saga_per_player
                ON sell_sagas(player_uuid)
                WHERE state IN ('PREPARED', 'ESCROWED', 'RETURN_PENDING', 'MANUAL_HOLD')
                """,
                "CREATE INDEX sell_sagas_state_idx ON sell_sagas(state, sale_sequence)",
                "CREATE INDEX sell_receipts_player_idx ON sell_receipts(player_uuid, receipt_sequence)",
                """
                CREATE TRIGGER sell_sagas_identity_immutable
                BEFORE UPDATE OF
                    sale_id, receipt_id, event_id, money_operation_id, player_uuid, request_sha256,
                    item_manifest_sha256, price_catalog_sha256, item_count,
                    total_quantity, total_cents, created_at_ms
                ON sell_sagas
                BEGIN
                    SELECT RAISE(ABORT, 'sell saga identity is immutable');
                END
                """,
                """
                CREATE TRIGGER sell_sagas_transition_guard
                BEFORE UPDATE OF state, revision ON sell_sagas
                BEGIN
                    SELECT CASE WHEN NEW.revision <> OLD.revision + 1
                        THEN RAISE(ABORT, 'sell saga revision must advance exactly once') END;
                    SELECT CASE WHEN NOT (
                        (OLD.state = 'PREPARED' AND NEW.state IN ('ESCROWED', 'CANCELLED', 'MANUAL_HOLD'))
                        OR (OLD.state = 'ESCROWED' AND NEW.state IN ('COMPLETED', 'RETURN_PENDING', 'MANUAL_HOLD'))
                        OR (OLD.state = 'RETURN_PENDING' AND NEW.state IN ('RETURNED', 'MANUAL_HOLD'))
                    ) THEN RAISE(ABORT, 'illegal sell saga transition') END;
                END
                """,
                """
                CREATE TRIGGER sell_sagas_state_metadata_guard
                BEFORE UPDATE OF escrowed_at_ms, terminal_at_ms, failure_code
                ON sell_sagas
                BEGIN
                    SELECT CASE WHEN NEW.state = OLD.state
                                      OR NEW.revision <> OLD.revision + 1
                        THEN RAISE(ABORT, 'sell saga state metadata requires one legal transition') END;
                    SELECT CASE WHEN (
                        NEW.state = 'ESCROWED'
                        AND (OLD.escrowed_at_ms IS NOT NULL OR NEW.escrowed_at_ms IS NULL)
                    ) OR (
                        NEW.state <> 'ESCROWED'
                        AND NEW.escrowed_at_ms IS NOT OLD.escrowed_at_ms
                    ) THEN RAISE(ABORT, 'sell escrow timestamp does not match transition') END;
                    SELECT CASE WHEN (
                        NEW.state IN ('COMPLETED', 'CANCELLED', 'RETURNED', 'MANUAL_HOLD')
                        AND (OLD.terminal_at_ms IS NOT NULL OR NEW.terminal_at_ms IS NULL)
                    ) OR (
                        NEW.state NOT IN ('COMPLETED', 'CANCELLED', 'RETURNED', 'MANUAL_HOLD')
                        AND NEW.terminal_at_ms IS NOT OLD.terminal_at_ms
                    ) THEN RAISE(ABORT, 'sell terminal timestamp does not match transition') END;
                END
                """,
                """
                CREATE TRIGGER sell_sagas_no_delete
                BEFORE DELETE ON sell_sagas
                BEGIN
                    SELECT RAISE(ABORT, 'sell sagas are append-only');
                END
                """,
                """
                CREATE TRIGGER sell_items_immutable_update
                BEFORE UPDATE ON sell_escrow_items
                BEGIN
                    SELECT RAISE(ABORT, 'sell escrow items are immutable');
                END
                """,
                """
                CREATE TRIGGER sell_items_no_delete
                BEFORE DELETE ON sell_escrow_items
                BEGIN
                    SELECT RAISE(ABORT, 'sell escrow items are append-only');
                END
                """,
                """
                CREATE TRIGGER sell_transitions_immutable_update
                BEFORE UPDATE ON sell_saga_transitions
                BEGIN
                    SELECT RAISE(ABORT, 'sell transitions are immutable');
                END
                """,
                """
                CREATE TRIGGER sell_transitions_insert_guard
                BEFORE INSERT ON sell_saga_transitions
                BEGIN
                    SELECT CASE WHEN NOT EXISTS (
                        SELECT 1 FROM sell_sagas saga
                        WHERE saga.sale_id = NEW.sale_id
                          AND saga.revision = NEW.revision
                          AND saga.state = NEW.to_state
                    ) THEN RAISE(ABORT, 'sell transition does not match saga state') END;
                    SELECT CASE WHEN NEW.revision = 0 AND NOT EXISTS (
                        SELECT 1 FROM sell_sagas saga
                        WHERE saga.sale_id = NEW.sale_id
                          AND NEW.from_state IS NULL
                          AND NEW.to_state = 'PREPARED'
                          AND NEW.cause_code = 'DURABLE_PREPARE'
                          AND NEW.proof_sha256 = saga.item_manifest_sha256
                          AND NEW.happened_at_ms = saga.created_at_ms
                    ) THEN RAISE(ABORT, 'initial sell transition proof is invalid') END;
                    SELECT CASE WHEN NEW.revision > 0 AND NOT EXISTS (
                        SELECT 1
                        FROM sell_saga_transitions previous
                        WHERE previous.sale_id = NEW.sale_id
                          AND previous.revision = NEW.revision - 1
                          AND previous.to_state = NEW.from_state
                          AND previous.happened_at_ms <= NEW.happened_at_ms
                          AND (
                              (NEW.from_state = 'PREPARED'
                                  AND NEW.to_state IN ('ESCROWED', 'CANCELLED', 'MANUAL_HOLD'))
                              OR (NEW.from_state = 'ESCROWED'
                                  AND NEW.to_state IN ('COMPLETED', 'RETURN_PENDING', 'MANUAL_HOLD'))
                              OR (NEW.from_state = 'RETURN_PENDING'
                                  AND NEW.to_state IN ('RETURNED', 'MANUAL_HOLD'))
                          )
                    ) THEN RAISE(ABORT, 'sell transition history is not append-only or legal') END;
                    SELECT CASE WHEN
                        NEW.to_state IN ('ESCROWED', 'RETURNED')
                        AND NEW.proof_sha256 IS NULL
                    THEN RAISE(ABORT, 'sell playerdata barrier proof is required') END;
                END
                """,
                """
                CREATE TRIGGER sell_transitions_no_delete
                BEFORE DELETE ON sell_saga_transitions
                BEGIN
                    SELECT RAISE(ABORT, 'sell transitions are append-only');
                END
                """,
                """
                CREATE TRIGGER sell_attempts_immutable_update
                BEFORE UPDATE ON sell_saga_attempts
                BEGIN
                    SELECT RAISE(ABORT, 'sell attempts are immutable');
                END
                """,
                """
                CREATE TRIGGER sell_attempts_no_delete
                BEFORE DELETE ON sell_saga_attempts
                BEGIN
                    SELECT RAISE(ABORT, 'sell attempts are append-only');
                END
                """,
                """
                CREATE TRIGGER sell_receipts_insert_guard
                BEFORE INSERT ON sell_receipts
                BEGIN
                    SELECT CASE WHEN NOT EXISTS (
                        SELECT 1
                        FROM sell_sagas saga
                        JOIN money_transactions transaction_record
                          ON transaction_record.operation_id = saga.money_operation_id
                        WHERE saga.sale_id = NEW.sale_id
                          AND saga.receipt_id = NEW.receipt_id
                          AND saga.player_uuid = NEW.player_uuid
                          AND saga.total_cents = NEW.total_cents
                          AND saga.item_manifest_sha256 = NEW.item_manifest_sha256
                          AND saga.price_catalog_sha256 = NEW.price_catalog_sha256
                          AND saga.money_operation_id = NEW.money_operation_id
                          AND transaction_record.state = 'POSTED'
                          AND transaction_record.result_code = 'APPLIED'
                          AND transaction_record.decided_at_ms = NEW.completed_at_ms
                          AND transaction_record.reason_code = 'SELL'
                          AND transaction_record.operation_type = 'CREDIT_FROM_SYSTEM'
                          AND (
                              SELECT COUNT(*)
                              FROM money_transaction_requests request
                              WHERE request.operation_id = transaction_record.operation_id
                          ) = 2
                          AND (
                              SELECT COUNT(*)
                              FROM money_transaction_requests request
                              WHERE request.operation_id = transaction_record.operation_id
                                AND request.kind = 'SYSTEM'
                                AND request.system_code = 'sell_source'
                                AND request.player_uuid IS NULL
                                AND request.direction = 'DEBIT'
                                AND request.amount_cents = NEW.total_cents
                          ) = 1
                          AND (
                              SELECT COUNT(*)
                              FROM money_transaction_requests request
                              WHERE request.operation_id = transaction_record.operation_id
                                AND request.kind = 'PLAYER'
                                AND request.player_uuid = NEW.player_uuid
                                AND request.system_code IS NULL
                                AND request.direction = 'CREDIT'
                                AND request.amount_cents = NEW.total_cents
                          ) = 1
                          AND (
                              SELECT COUNT(*)
                              FROM money_ledger_entries entry
                              WHERE entry.operation_id = transaction_record.operation_id
                          ) = 2
                          AND (
                              SELECT COUNT(*)
                              FROM money_ledger_entries entry
                              JOIN money_accounts account ON account.account_id = entry.account_id
                              WHERE entry.operation_id = transaction_record.operation_id
                                AND account.kind = 'SYSTEM'
                                AND account.system_code = 'sell_source'
                                AND entry.delta_cents = -NEW.total_cents
                          ) = 1
                          AND (
                              SELECT COUNT(*)
                              FROM money_ledger_entries entry
                              JOIN money_accounts account ON account.account_id = entry.account_id
                              WHERE entry.operation_id = transaction_record.operation_id
                                AND account.kind = 'PLAYER'
                                AND account.player_uuid = NEW.player_uuid
                                AND entry.delta_cents = NEW.total_cents
                          ) = 1
                    ) THEN RAISE(ABORT, 'sell receipt lacks exact posted Money proof') END;
                END
                """,
                """
                CREATE TRIGGER sell_receipts_immutable_update
                BEFORE UPDATE ON sell_receipts
                BEGIN
                    SELECT RAISE(ABORT, 'sell receipts are immutable');
                END
                """,
                """
                CREATE TRIGGER sell_receipts_no_delete
                BEFORE DELETE ON sell_receipts
                BEGIN
                    SELECT RAISE(ABORT, 'sell receipts are append-only');
                END
                """,
                """
                CREATE TRIGGER sell_outbox_insert_guard
                BEFORE INSERT ON sell_outbox
                BEGIN
                    SELECT CASE WHEN NOT EXISTS (
                        SELECT 1
                        FROM sell_sagas saga
                        JOIN sell_receipts receipt
                          ON receipt.sale_id = saga.sale_id
                        WHERE saga.sale_id = NEW.sale_id
                          AND saga.event_id = NEW.event_id
                          AND receipt.receipt_id = NEW.receipt_id
                          AND receipt.player_uuid = NEW.player_uuid
                          AND receipt.receipt_canonical = NEW.payload_canonical
                          AND receipt.receipt_sha256 = NEW.payload_sha256
                          AND receipt.completed_at_ms = NEW.created_at_ms
                    ) THEN RAISE(ABORT, 'sell outbox lacks exact receipt proof') END;
                END
                """,
                """
                CREATE TRIGGER sell_outbox_immutable_update
                BEFORE UPDATE ON sell_outbox
                BEGIN
                    SELECT RAISE(ABORT, 'sell outbox is immutable');
                END
                """,
                """
                CREATE TRIGGER sell_outbox_no_delete
                BEFORE DELETE ON sell_outbox
                BEGIN
                    SELECT RAISE(ABORT, 'sell outbox is append-only');
                END
                """
        )), new MoneySchemaMigration(3, "auction-house-backend", false, List.of(
                String.format(Locale.ROOT, """
                CREATE TABLE auction_listings (
                    listing_sequence INTEGER PRIMARY KEY,
                    listing_id BLOB NOT NULL UNIQUE CHECK(length(listing_id) = 16),
                    seller_uuid BLOB NOT NULL CHECK(length(seller_uuid) = 16),
                    price_cents INTEGER NOT NULL CHECK(
                        typeof(price_cents) = 'integer'
                        AND price_cents BETWEEN 1 AND %d
                    ),
                    material_key TEXT NOT NULL CHECK(length(material_key) BETWEEN 1 AND 128),
                    quantity INTEGER NOT NULL CHECK(
                        typeof(quantity) = 'integer' AND quantity BETWEEN 1 AND 99
                    ),
                    serialization_version INTEGER NOT NULL CHECK(serialization_version = 1),
                    server_data_version INTEGER NOT NULL CHECK(
                        typeof(server_data_version) = 'integer'
                        AND server_data_version >= 1
                    ),
                    item_bytes BLOB NOT NULL CHECK(length(item_bytes) BETWEEN 1 AND 4194304),
                    item_sha256 BLOB NOT NULL CHECK(length(item_sha256) = 32),
                    state TEXT NOT NULL CHECK(state IN (
                        'PREPARING', 'ACTIVE', 'SOLD', 'CANCELLED', 'EXPIRED', 'QUARANTINED'
                    )),
                    revision INTEGER NOT NULL CHECK(typeof(revision) = 'integer' AND revision >= 0),
                    created_at_ms INTEGER NOT NULL CHECK(typeof(created_at_ms) = 'integer' AND created_at_ms >= 0),
                    activated_at_ms INTEGER CHECK(
                        activated_at_ms IS NULL
                        OR (typeof(activated_at_ms) = 'integer' AND activated_at_ms >= created_at_ms)
                    ),
                    expires_at_ms INTEGER NOT NULL CHECK(
                        typeof(expires_at_ms) = 'integer' AND expires_at_ms > created_at_ms
                    ),
                    terminal_at_ms INTEGER CHECK(
                        terminal_at_ms IS NULL
                        OR (typeof(terminal_at_ms) = 'integer' AND terminal_at_ms >= created_at_ms)
                    ),
                    buyer_uuid BLOB CHECK(buyer_uuid IS NULL OR length(buyer_uuid) = 16),
                    purchase_operation_id BLOB UNIQUE CHECK(
                        purchase_operation_id IS NULL OR length(purchase_operation_id) = 16
                    ),
                    failure_code TEXT CHECK(
                        failure_code IS NULL OR (
                            length(failure_code) BETWEEN 1 AND 96
                            AND failure_code NOT GLOB '*[^A-Z0-9_]*'
                        )
                    ),
                    CHECK(
                        (state = 'PREPARING'
                            AND revision = 0 AND activated_at_ms IS NULL
                            AND terminal_at_ms IS NULL AND buyer_uuid IS NULL
                            AND purchase_operation_id IS NULL)
                        OR
                        (state = 'ACTIVE'
                            AND activated_at_ms IS NOT NULL AND terminal_at_ms IS NULL
                            AND buyer_uuid IS NULL AND purchase_operation_id IS NULL
                            AND failure_code IS NULL)
                        OR
                        (state = 'SOLD'
                            AND activated_at_ms IS NOT NULL AND terminal_at_ms IS NOT NULL
                            AND buyer_uuid IS NOT NULL AND purchase_operation_id IS NOT NULL
                            AND failure_code IS NULL)
                        OR
                        (state IN ('CANCELLED', 'EXPIRED')
                            AND terminal_at_ms IS NOT NULL AND buyer_uuid IS NULL
                            AND purchase_operation_id IS NULL AND failure_code IS NULL)
                        OR
                        (state = 'QUARANTINED'
                            AND terminal_at_ms IS NOT NULL AND failure_code IS NOT NULL)
                    )
                ) STRICT
                """, hardMaximum),
                """
                CREATE TABLE auction_listing_transitions (
                    transition_sequence INTEGER PRIMARY KEY,
                    listing_id BLOB NOT NULL REFERENCES auction_listings(listing_id) ON DELETE RESTRICT,
                    revision INTEGER NOT NULL CHECK(typeof(revision) = 'integer' AND revision >= 0),
                    from_state TEXT CHECK(from_state IS NULL OR from_state IN (
                        'PREPARING', 'ACTIVE', 'SOLD', 'CANCELLED', 'EXPIRED', 'QUARANTINED'
                    )),
                    to_state TEXT NOT NULL CHECK(to_state IN (
                        'PREPARING', 'ACTIVE', 'SOLD', 'CANCELLED', 'EXPIRED', 'QUARANTINED'
                    )),
                    cause_code TEXT NOT NULL CHECK(
                        length(cause_code) BETWEEN 1 AND 96
                        AND cause_code NOT GLOB '*[^A-Z0-9_]*'
                    ),
                    proof_sha256 BLOB CHECK(proof_sha256 IS NULL OR length(proof_sha256) = 32),
                    happened_at_ms INTEGER NOT NULL CHECK(typeof(happened_at_ms) = 'integer' AND happened_at_ms >= 0),
                    UNIQUE(listing_id, revision)
                ) STRICT
                """,
                """
                CREATE TABLE auction_purchase_attempts (
                    attempt_sequence INTEGER PRIMARY KEY,
                    operation_id BLOB NOT NULL CHECK(length(operation_id) = 16),
                    listing_id BLOB NOT NULL REFERENCES auction_listings(listing_id) ON DELETE RESTRICT,
                    expected_revision INTEGER NOT NULL CHECK(
                        typeof(expected_revision) = 'integer' AND expected_revision >= 0
                    ),
                    buyer_uuid BLOB NOT NULL CHECK(length(buyer_uuid) = 16),
                    payload_sha256 BLOB NOT NULL CHECK(length(payload_sha256) = 32),
                    result_code TEXT NOT NULL CHECK(
                        length(result_code) BETWEEN 1 AND 64
                        AND result_code NOT GLOB '*[^A-Z0-9_]*'
                    ),
                    happened_at_ms INTEGER NOT NULL CHECK(typeof(happened_at_ms) = 'integer' AND happened_at_ms >= 0)
                ) STRICT
                """,
                """
                CREATE TABLE auction_deliveries (
                    delivery_sequence INTEGER PRIMARY KEY,
                    delivery_id BLOB NOT NULL UNIQUE CHECK(length(delivery_id) = 16),
                    listing_id BLOB NOT NULL UNIQUE REFERENCES auction_listings(listing_id) ON DELETE RESTRICT,
                    owner_uuid BLOB NOT NULL CHECK(length(owner_uuid) = 16),
                    kind TEXT NOT NULL CHECK(kind IN ('BUYER_PURCHASE', 'SELLER_RETURN')),
                    state TEXT NOT NULL CHECK(state IN ('PENDING', 'LEASED', 'DELIVERED', 'QUARANTINED')),
                    lease_token BLOB UNIQUE CHECK(lease_token IS NULL OR length(lease_token) = 16),
                    lease_started_at_ms INTEGER CHECK(
                        lease_started_at_ms IS NULL
                        OR (typeof(lease_started_at_ms) = 'integer' AND lease_started_at_ms >= 0)
                    ),
                    durability_proof_sha256 BLOB CHECK(
                        durability_proof_sha256 IS NULL OR length(durability_proof_sha256) = 32
                    ),
                    created_at_ms INTEGER NOT NULL CHECK(typeof(created_at_ms) = 'integer' AND created_at_ms >= 0),
                    delivered_at_ms INTEGER CHECK(
                        delivered_at_ms IS NULL
                        OR (typeof(delivered_at_ms) = 'integer' AND delivered_at_ms >= created_at_ms)
                    ),
                    failure_code TEXT CHECK(
                        failure_code IS NULL OR (
                            length(failure_code) BETWEEN 1 AND 96
                            AND failure_code NOT GLOB '*[^A-Z0-9_]*'
                        )
                    ),
                    CHECK(
                        (state = 'PENDING' AND lease_token IS NULL
                            AND lease_started_at_ms IS NULL AND delivered_at_ms IS NULL
                            AND durability_proof_sha256 IS NULL AND failure_code IS NULL)
                        OR
                        (state = 'LEASED' AND lease_token IS NOT NULL
                            AND lease_started_at_ms IS NOT NULL AND delivered_at_ms IS NULL
                            AND durability_proof_sha256 IS NULL AND failure_code IS NULL)
                        OR
                        (state = 'DELIVERED' AND lease_token IS NOT NULL
                            AND lease_started_at_ms IS NOT NULL AND delivered_at_ms IS NOT NULL
                            AND durability_proof_sha256 IS NOT NULL AND failure_code IS NULL)
                        OR
                        (state = 'QUARANTINED' AND delivered_at_ms IS NULL
                            AND failure_code IS NOT NULL)
                    )
                ) STRICT
                """,
                String.format(Locale.ROOT, """
                CREATE TABLE auction_seller_notifications (
                    notification_sequence INTEGER PRIMARY KEY,
                    notification_id BLOB NOT NULL UNIQUE CHECK(length(notification_id) = 16),
                    listing_id BLOB NOT NULL UNIQUE REFERENCES auction_listings(listing_id) ON DELETE RESTRICT,
                    seller_uuid BLOB NOT NULL CHECK(length(seller_uuid) = 16),
                    buyer_uuid BLOB NOT NULL CHECK(length(buyer_uuid) = 16),
                    received_cents INTEGER NOT NULL CHECK(
                        typeof(received_cents) = 'integer'
                        AND received_cents BETWEEN 1 AND %d
                    ),
                    state TEXT NOT NULL CHECK(state IN ('PENDING', 'DELIVERED')),
                    created_at_ms INTEGER NOT NULL CHECK(typeof(created_at_ms) = 'integer' AND created_at_ms >= 0),
                    delivered_at_ms INTEGER CHECK(
                        delivered_at_ms IS NULL
                        OR (typeof(delivered_at_ms) = 'integer' AND delivered_at_ms >= created_at_ms)
                    ),
                    CHECK(
                        (state = 'PENDING' AND delivered_at_ms IS NULL)
                        OR (state = 'DELIVERED' AND delivered_at_ms IS NOT NULL)
                    )
                ) STRICT
                """, hardMaximum),
                """
                CREATE INDEX auction_active_expiry_idx
                ON auction_listings(state, expires_at_ms, listing_sequence)
                """,
                """
                CREATE INDEX auction_seller_state_idx
                ON auction_listings(seller_uuid, state, listing_sequence)
                """,
                """
                CREATE INDEX auction_delivery_owner_idx
                ON auction_deliveries(owner_uuid, state, delivery_sequence)
                """,
                """
                CREATE INDEX auction_purchase_operation_idx
                ON auction_purchase_attempts(operation_id, attempt_sequence)
                """,
                """
                CREATE TRIGGER auction_listing_identity_immutable
                BEFORE UPDATE OF
                    listing_id, seller_uuid, price_cents, material_key, quantity,
                    serialization_version, server_data_version, item_bytes,
                    item_sha256, created_at_ms, expires_at_ms
                ON auction_listings
                BEGIN
                    SELECT RAISE(ABORT, 'auction listing identity is immutable');
                END
                """,
                """
                CREATE TRIGGER auction_listing_transition_guard
                BEFORE UPDATE OF state, revision ON auction_listings
                BEGIN
                    SELECT CASE WHEN NEW.revision <> OLD.revision + 1
                        THEN RAISE(ABORT, 'auction listing revision must advance exactly once') END;
                    SELECT CASE WHEN NOT (
                        (OLD.state = 'PREPARING' AND NEW.state IN ('ACTIVE', 'CANCELLED', 'QUARANTINED'))
                        OR (OLD.state = 'ACTIVE' AND NEW.state IN ('SOLD', 'CANCELLED', 'EXPIRED', 'QUARANTINED'))
                    ) THEN RAISE(ABORT, 'illegal auction listing transition') END;
                END
                """,
                """
                CREATE TRIGGER auction_listings_no_delete
                BEFORE DELETE ON auction_listings
                BEGIN
                    SELECT RAISE(ABORT, 'auction listings retain escrow evidence');
                END
                """,
                """
                CREATE TRIGGER auction_transitions_immutable
                BEFORE UPDATE ON auction_listing_transitions
                BEGIN
                    SELECT RAISE(ABORT, 'auction transitions are append-only');
                END
                """,
                """
                CREATE TRIGGER auction_transitions_no_delete
                BEFORE DELETE ON auction_listing_transitions
                BEGIN
                    SELECT RAISE(ABORT, 'auction transitions are append-only');
                END
                """,
                """
                CREATE TRIGGER auction_attempts_immutable
                BEFORE UPDATE ON auction_purchase_attempts
                BEGIN
                    SELECT RAISE(ABORT, 'auction purchase attempts are append-only');
                END
                """,
                """
                CREATE TRIGGER auction_attempts_no_delete
                BEFORE DELETE ON auction_purchase_attempts
                BEGIN
                    SELECT RAISE(ABORT, 'auction purchase attempts are append-only');
                END
                """,
                """
                CREATE TRIGGER auction_delivery_identity_immutable
                BEFORE UPDATE OF delivery_id, listing_id, owner_uuid, kind, created_at_ms
                ON auction_deliveries
                BEGIN
                    SELECT RAISE(ABORT, 'auction delivery identity is immutable');
                END
                """,
                """
                CREATE TRIGGER auction_delivery_transition_guard
                BEFORE UPDATE OF state ON auction_deliveries
                BEGIN
                    SELECT CASE WHEN NOT (
                        (OLD.state = 'PENDING' AND NEW.state IN ('LEASED', 'QUARANTINED'))
                        OR (OLD.state = 'LEASED' AND NEW.state IN ('DELIVERED', 'QUARANTINED'))
                    ) THEN RAISE(ABORT, 'illegal auction delivery transition') END;
                END
                """,
                """
                CREATE TRIGGER auction_deliveries_no_delete
                BEFORE DELETE ON auction_deliveries
                BEGIN
                    SELECT RAISE(ABORT, 'auction deliveries retain escrow evidence');
                END
                """,
                """
                CREATE TRIGGER auction_notifications_identity_immutable
                BEFORE UPDATE OF notification_id, listing_id, seller_uuid, buyer_uuid,
                    received_cents, created_at_ms
                ON auction_seller_notifications
                BEGIN
                    SELECT RAISE(ABORT, 'auction notification identity is immutable');
                END
                """,
                """
                CREATE TRIGGER auction_notifications_no_delete
                BEFORE DELETE ON auction_seller_notifications
                BEGIN
                    SELECT RAISE(ABORT, 'auction notifications retain audit evidence');
                END
                """
        )), new MoneySchemaMigration(4, "economy-operator-audit", false, List.of(
                """
                CREATE TABLE auction_moderation_attempts (
                    attempt_sequence INTEGER PRIMARY KEY,
                    operation_id BLOB NOT NULL CHECK(length(operation_id) = 16),
                    listing_id BLOB NOT NULL REFERENCES auction_listings(listing_id) ON DELETE RESTRICT,
                    expected_revision INTEGER NOT NULL CHECK(
                        typeof(expected_revision) = 'integer' AND expected_revision >= 0
                    ),
                    actor_type TEXT NOT NULL CHECK(actor_type IN ('PLAYER', 'CONSOLE')),
                    actor_id TEXT NOT NULL CHECK(length(actor_id) BETWEEN 1 AND 64),
                    actor_name TEXT NOT NULL CHECK(length(actor_name) BETWEEN 1 AND 32),
                    reason TEXT NOT NULL CHECK(length(reason) BETWEEN 1 AND 160),
                    payload_sha256 BLOB NOT NULL CHECK(length(payload_sha256) = 32),
                    result_code TEXT NOT NULL CHECK(
                        length(result_code) BETWEEN 1 AND 64
                        AND result_code NOT GLOB '*[^A-Z0-9_]*'
                    ),
                    happened_at_ms INTEGER NOT NULL CHECK(
                        typeof(happened_at_ms) = 'integer' AND happened_at_ms >= 0
                    )
                ) STRICT
                """,
                """
                CREATE UNIQUE INDEX auction_moderation_operation_idx
                ON auction_moderation_attempts(operation_id)
                """,
                """
                CREATE INDEX auction_moderation_listing_idx
                ON auction_moderation_attempts(listing_id, attempt_sequence)
                """,
                """
                CREATE TRIGGER auction_moderation_attempts_immutable
                BEFORE UPDATE ON auction_moderation_attempts
                BEGIN
                    SELECT RAISE(ABORT, 'auction moderation attempts are append-only');
                END
                """,
                """
                CREATE TRIGGER auction_moderation_attempts_no_delete
                BEFORE DELETE ON auction_moderation_attempts
                BEGIN
                    SELECT RAISE(ABORT, 'auction moderation attempts are append-only');
                END
                """
        )), new MoneySchemaMigration(5, "native-sell-inventory-boundary", false, List.of(
                """
                CREATE TABLE sell_native_sessions (
                    session_sequence INTEGER PRIMARY KEY,
                    session_id BLOB NOT NULL UNIQUE CHECK(length(session_id) = 16),
                    player_uuid BLOB NOT NULL CHECK(length(player_uuid) = 16),
                    state TEXT NOT NULL CHECK(state IN (
                        'OPEN', 'PREPARED', 'FINISHED', 'RESTORED', 'MANUAL_HOLD'
                    )),
                    revision INTEGER NOT NULL CHECK(typeof(revision) = 'integer' AND revision >= 0),
                    baseline_bytes BLOB NOT NULL CHECK(length(baseline_bytes) BETWEEN 1 AND 8388608),
                    baseline_sha256 BLOB NOT NULL CHECK(length(baseline_sha256) = 32),
                    post_inventory_bytes BLOB CHECK(
                        post_inventory_bytes IS NULL
                        OR length(post_inventory_bytes) BETWEEN 1 AND 8388608
                    ),
                    post_inventory_sha256 BLOB CHECK(
                        post_inventory_sha256 IS NULL OR length(post_inventory_sha256) = 32
                    ),
                    sale_id BLOB UNIQUE REFERENCES sell_sagas(sale_id) ON DELETE RESTRICT,
                    created_at_ms INTEGER NOT NULL CHECK(
                        typeof(created_at_ms) = 'integer' AND created_at_ms >= 0
                    ),
                    updated_at_ms INTEGER NOT NULL CHECK(
                        typeof(updated_at_ms) = 'integer' AND updated_at_ms >= created_at_ms
                    ),
                    failure_code TEXT CHECK(
                        failure_code IS NULL OR length(failure_code) BETWEEN 1 AND 96
                    ),
                    CHECK(
                        (sale_id IS NULL AND post_inventory_bytes IS NULL
                            AND post_inventory_sha256 IS NULL)
                        OR
                        (sale_id IS NOT NULL AND post_inventory_bytes IS NOT NULL
                            AND post_inventory_sha256 IS NOT NULL)
                    ),
                    CHECK(state <> 'PREPARED' OR sale_id IS NOT NULL)
                ) STRICT
                """,
                """
                CREATE UNIQUE INDEX sell_native_one_active_per_player
                ON sell_native_sessions(player_uuid)
                WHERE state IN ('OPEN', 'PREPARED')
                """,
                """
                CREATE INDEX sell_native_sale_idx
                ON sell_native_sessions(sale_id)
                WHERE sale_id IS NOT NULL
                """,
                """
                CREATE TRIGGER sell_native_identity_immutable
                BEFORE UPDATE OF session_id, player_uuid, baseline_bytes, baseline_sha256
                ON sell_native_sessions
                BEGIN
                    SELECT RAISE(ABORT, 'native sell session identity is immutable');
                END
                """,
                """
                CREATE TRIGGER sell_native_transition_guard
                BEFORE UPDATE OF state, revision ON sell_native_sessions
                BEGIN
                    SELECT CASE WHEN NEW.revision <> OLD.revision + 1
                        OR NOT (
                            (OLD.state = 'OPEN' AND NEW.state IN ('PREPARED', 'RESTORED', 'MANUAL_HOLD'))
                            OR
                            (OLD.state = 'PREPARED' AND NEW.state IN ('FINISHED', 'RESTORED', 'MANUAL_HOLD'))
                        )
                    THEN RAISE(ABORT, 'invalid native sell session transition') END;
                END
                """,
                """
                CREATE TRIGGER sell_native_no_delete
                BEFORE DELETE ON sell_native_sessions
                BEGIN
                    SELECT RAISE(ABORT, 'native sell sessions retain recovery evidence');
                END
                """
        )), new MoneySchemaMigration(6, "bounty-escrow-ledger", false, List.of(
                """
                INSERT INTO money_accounts(
                    account_key, kind, system_code, system_policy, created_at_ms
                ) VALUES ('system:bounty_escrow', 'SYSTEM', 'bounty_escrow', 'BIDIRECTIONAL', 0)
                """,
                """
                INSERT INTO money_balance_projection(account_id, balance_cents, revision, updated_at_ms)
                SELECT account_id, 0, 0, 0 FROM money_accounts
                WHERE account_key = 'system:bounty_escrow'
                """,
                String.format(Locale.ROOT, """
                CREATE TABLE bounty_aggregates (
                    target_uuid BLOB NOT NULL PRIMARY KEY CHECK(length(target_uuid) = 16),
                    total_cents INTEGER NOT NULL CHECK(
                        typeof(total_cents) = 'integer'
                        AND total_cents >= 0
                        AND total_cents <= %d
                    ),
                    version INTEGER NOT NULL CHECK(typeof(version) = 'integer' AND version >= 1),
                    contribution_count INTEGER NOT NULL CHECK(
                        typeof(contribution_count) = 'integer' AND contribution_count >= 0
                    ),
                    created_at_ms INTEGER NOT NULL CHECK(
                        typeof(created_at_ms) = 'integer' AND created_at_ms >= 0
                    ),
                    updated_at_ms INTEGER NOT NULL CHECK(
                        typeof(updated_at_ms) = 'integer' AND updated_at_ms >= created_at_ms
                    ),
                    CHECK(total_cents = 0 OR contribution_count > 0)
                ) STRICT
                """, hardMaximum),
                """
                CREATE INDEX bounty_aggregates_active_idx
                ON bounty_aggregates(total_cents)
                WHERE total_cents > 0
                """,
                String.format(Locale.ROOT, """
                CREATE TABLE bounty_contributions (
                    contribution_sequence INTEGER PRIMARY KEY,
                    contribution_id BLOB NOT NULL UNIQUE CHECK(length(contribution_id) = 16),
                    money_operation_id BLOB NOT NULL UNIQUE CHECK(length(money_operation_id) = 16)
                        REFERENCES money_transactions(operation_id) ON DELETE RESTRICT,
                    target_uuid BLOB NOT NULL CHECK(length(target_uuid) = 16)
                        REFERENCES bounty_aggregates(target_uuid) ON DELETE RESTRICT,
                    contributor_uuid BLOB NOT NULL CHECK(length(contributor_uuid) = 16),
                    amount_cents INTEGER NOT NULL CHECK(
                        typeof(amount_cents) = 'integer'
                        AND amount_cents > 0
                        AND amount_cents <= %d
                    ),
                    aggregate_version INTEGER NOT NULL CHECK(
                        typeof(aggregate_version) = 'integer' AND aggregate_version >= 1
                    ),
                    state TEXT NOT NULL CHECK(state IN ('ACTIVE', 'SETTLED')),
                    settled_payout_id BLOB CHECK(
                        settled_payout_id IS NULL OR length(settled_payout_id) = 16
                    ),
                    created_at_ms INTEGER NOT NULL CHECK(
                        typeof(created_at_ms) = 'integer' AND created_at_ms >= 0
                    ),
                    UNIQUE(target_uuid, aggregate_version),
                    CHECK(
                        (state = 'ACTIVE' AND settled_payout_id IS NULL)
                        OR (state = 'SETTLED' AND settled_payout_id IS NOT NULL)
                    )
                ) STRICT
                """, hardMaximum),
                """
                CREATE INDEX bounty_contributions_active_idx
                ON bounty_contributions(target_uuid)
                WHERE state = 'ACTIVE'
                """,
                String.format(Locale.ROOT, """
                CREATE TABLE bounty_payouts (
                    payout_sequence INTEGER PRIMARY KEY,
                    payout_id BLOB NOT NULL UNIQUE CHECK(length(payout_id) = 16),
                    money_operation_id BLOB NOT NULL UNIQUE CHECK(length(money_operation_id) = 16)
                        REFERENCES money_transactions(operation_id) ON DELETE RESTRICT,
                    target_uuid BLOB NOT NULL CHECK(length(target_uuid) = 16)
                        REFERENCES bounty_aggregates(target_uuid) ON DELETE RESTRICT,
                    recipient_uuid BLOB NOT NULL CHECK(length(recipient_uuid) = 16),
                    amount_cents INTEGER NOT NULL CHECK(
                        typeof(amount_cents) = 'integer'
                        AND amount_cents > 0
                        AND amount_cents <= %d
                    ),
                    claimed_version INTEGER NOT NULL CHECK(
                        typeof(claimed_version) = 'integer' AND claimed_version >= 1
                    ),
                    cause TEXT NOT NULL CHECK(length(cause) BETWEEN 1 AND 48),
                    created_at_ms INTEGER NOT NULL CHECK(
                        typeof(created_at_ms) = 'integer' AND created_at_ms >= 0
                    ),
                    UNIQUE(target_uuid, claimed_version)
                ) STRICT
                """, hardMaximum),
                """
                CREATE TRIGGER bounty_aggregates_transition_guard
                BEFORE UPDATE ON bounty_aggregates
                BEGIN
                    SELECT CASE WHEN NEW.target_uuid <> OLD.target_uuid
                        OR NEW.version <> OLD.version + 1
                        OR NEW.created_at_ms <> OLD.created_at_ms
                        OR NEW.updated_at_ms < OLD.updated_at_ms
                        OR NEW.contribution_count < OLD.contribution_count
                    THEN RAISE(ABORT, 'invalid bounty aggregate transition') END;
                END
                """,
                """
                CREATE TRIGGER bounty_aggregates_no_delete
                BEFORE DELETE ON bounty_aggregates
                BEGIN
                    SELECT RAISE(ABORT, 'bounty aggregates retain settlement lineage');
                END
                """,
                """
                CREATE TRIGGER bounty_contributions_insert_guard
                BEFORE INSERT ON bounty_contributions
                BEGIN
                    SELECT CASE WHEN NOT EXISTS (
                        SELECT 1
                        FROM money_transactions transaction_record
                        WHERE transaction_record.operation_id = NEW.money_operation_id
                          AND transaction_record.state = 'POSTED'
                          AND transaction_record.result_code = 'APPLIED'
                          AND transaction_record.reason_code = 'BOUNTY_PLACEMENT'
                          AND transaction_record.operation_type = 'BALANCED_POSTING'
                          AND (
                              SELECT COUNT(*)
                              FROM money_ledger_entries entry
                              WHERE entry.operation_id = transaction_record.operation_id
                          ) = 2
                          AND (
                              SELECT COUNT(*)
                              FROM money_ledger_entries entry
                              JOIN money_accounts account ON account.account_id = entry.account_id
                              WHERE entry.operation_id = transaction_record.operation_id
                                AND account.kind = 'PLAYER'
                                AND account.player_uuid = NEW.contributor_uuid
                                AND entry.delta_cents = -NEW.amount_cents
                          ) = 1
                          AND (
                              SELECT COUNT(*)
                              FROM money_ledger_entries entry
                              JOIN money_accounts account ON account.account_id = entry.account_id
                              WHERE entry.operation_id = transaction_record.operation_id
                                AND account.kind = 'SYSTEM'
                                AND account.system_code = 'bounty_escrow'
                                AND entry.delta_cents = NEW.amount_cents
                          ) = 1
                    ) THEN RAISE(ABORT, 'bounty contribution lacks exact posted Money proof') END;
                END
                """,
                """
                CREATE TRIGGER bounty_contributions_settlement_guard
                BEFORE UPDATE ON bounty_contributions
                BEGIN
                    SELECT CASE WHEN NEW.contribution_id <> OLD.contribution_id
                        OR NEW.money_operation_id <> OLD.money_operation_id
                        OR NEW.target_uuid <> OLD.target_uuid
                        OR NEW.contributor_uuid <> OLD.contributor_uuid
                        OR NEW.amount_cents <> OLD.amount_cents
                        OR NEW.aggregate_version <> OLD.aggregate_version
                        OR NEW.created_at_ms <> OLD.created_at_ms
                        OR OLD.state <> 'ACTIVE'
                        OR NEW.state <> 'SETTLED'
                        OR NEW.settled_payout_id IS NULL
                    THEN RAISE(ABORT, 'bounty contributions settle once and are otherwise immutable') END;
                END
                """,
                """
                CREATE TRIGGER bounty_contributions_no_delete
                BEFORE DELETE ON bounty_contributions
                BEGIN
                    SELECT RAISE(ABORT, 'bounty contributions are append-only');
                END
                """,
                """
                CREATE TRIGGER bounty_payouts_insert_guard
                BEFORE INSERT ON bounty_payouts
                BEGIN
                    SELECT CASE WHEN NOT EXISTS (
                        SELECT 1
                        FROM money_transactions transaction_record
                        WHERE transaction_record.operation_id = NEW.money_operation_id
                          AND transaction_record.state = 'POSTED'
                          AND transaction_record.result_code = 'APPLIED'
                          AND transaction_record.reason_code = 'BOUNTY_PAYOUT'
                          AND transaction_record.operation_type = 'BALANCED_POSTING'
                          AND (
                              SELECT COUNT(*)
                              FROM money_ledger_entries entry
                              WHERE entry.operation_id = transaction_record.operation_id
                          ) = 2
                          AND (
                              SELECT COUNT(*)
                              FROM money_ledger_entries entry
                              JOIN money_accounts account ON account.account_id = entry.account_id
                              WHERE entry.operation_id = transaction_record.operation_id
                                AND account.kind = 'SYSTEM'
                                AND account.system_code = 'bounty_escrow'
                                AND entry.delta_cents = -NEW.amount_cents
                          ) = 1
                          AND (
                              SELECT COUNT(*)
                              FROM money_ledger_entries entry
                              JOIN money_accounts account ON account.account_id = entry.account_id
                              WHERE entry.operation_id = transaction_record.operation_id
                                AND account.kind = 'PLAYER'
                                AND account.player_uuid = NEW.recipient_uuid
                                AND entry.delta_cents = NEW.amount_cents
                          ) = 1
                    ) THEN RAISE(ABORT, 'bounty payout lacks exact posted Money proof') END;
                    SELECT CASE WHEN NOT EXISTS (
                        SELECT 1
                        FROM bounty_aggregates aggregate
                        WHERE aggregate.target_uuid = NEW.target_uuid
                          AND aggregate.total_cents = 0
                          AND aggregate.version = NEW.claimed_version + 1
                    ) THEN RAISE(ABORT, 'bounty payout must clear its exact aggregate version') END;
                    SELECT CASE WHEN NEW.amount_cents <> (
                        SELECT COALESCE(SUM(contribution.amount_cents), 0)
                        FROM bounty_contributions contribution
                        WHERE contribution.target_uuid = NEW.target_uuid
                          AND contribution.settled_payout_id = NEW.payout_id
                    ) THEN RAISE(ABORT, 'bounty payout must settle its exact contributions') END;
                END
                """,
                """
                CREATE TRIGGER bounty_payouts_immutable_update
                BEFORE UPDATE ON bounty_payouts
                BEGIN
                    SELECT RAISE(ABORT, 'bounty payouts are immutable');
                END
                """,
                """
                CREATE TRIGGER bounty_payouts_no_delete
                BEFORE DELETE ON bounty_payouts
                BEGIN
                    SELECT RAISE(ABORT, 'bounty payouts are append-only');
                END
                """
        )), new MoneySchemaMigration(7, "money-shop-sink", false, List.of(
                """
                INSERT INTO money_accounts(account_key, kind, system_code, system_policy, created_at_ms)
                VALUES ('system:money_shop_sink', 'SYSTEM', 'money_shop_sink', 'SINK_ONLY', 0)
                """,
                """
                INSERT INTO money_balance_projection(account_id, balance_cents, revision, updated_at_ms)
                SELECT account_id, 0, 0, 0 FROM money_accounts
                WHERE account_key = 'system:money_shop_sink'
                """
        )));
        List<MoneySchemaMigration> result = new ArrayList<>(previous);
        result.add(nativeEscrowWithoutPlayerSlots(previous));
        result.add(new MoneySchemaMigration(9, "sell-axe-chest-sources", false, List.of(
                """
                CREATE TABLE sell_chest_sources (
                    sale_id BLOB NOT NULL PRIMARY KEY REFERENCES sell_sagas(sale_id) CHECK(length(sale_id) = 16),
                    source_bytes BLOB NOT NULL CHECK(length(source_bytes) BETWEEN 1 AND 16777216),
                    source_sha256 BLOB NOT NULL CHECK(length(source_sha256) = 32),
                    released INTEGER NOT NULL DEFAULT 0 CHECK(released IN (0, 1))
                )
                """,
                """
                CREATE TRIGGER sell_chest_sources_immutable_update
                BEFORE UPDATE ON sell_chest_sources
                WHEN NEW.sale_id <> OLD.sale_id OR NEW.source_bytes <> OLD.source_bytes
                  OR NEW.source_sha256 <> OLD.source_sha256 OR NEW.released < OLD.released
                  OR (NEW.released = 1 AND NOT EXISTS (
                    SELECT 1 FROM sell_sagas WHERE sale_id = NEW.sale_id
                      AND state IN ('COMPLETED', 'CANCELLED', 'RETURNED')))
                BEGIN SELECT RAISE(ABORT, 'chest source is immutable until terminal release'); END
                """,
                """
                CREATE TRIGGER sell_chest_sources_no_delete BEFORE DELETE ON sell_chest_sources
                BEGIN SELECT RAISE(ABORT, 'chest sources are append-only'); END
                """)));
        result.add(BankSchema.migration());
        result.add(BankSchema.stackMigration());
        result.add(BankSchema.pendingPolicyMigration());
        return List.copyOf(result);
    }

    private static MoneySchemaMigration nativeEscrowWithoutPlayerSlots(
            List<MoneySchemaMigration> previous
    ) {
        Map<String, SchemaObject> objects = expectedSchemaObjects(previous, 7);
        String table = objects.get("sell_escrow_items").sql().replace(
                "source_slot INTEGER NOT NULL CHECK(typeof(source_slot) = 'integer' AND source_slot BETWEEN 0 AND 35)",
                "source_slot INTEGER CHECK(source_slot IS NULL OR (typeof(source_slot) = 'integer' AND source_slot BETWEEN 0 AND 35))");
        // Preserve every old coordinate, item byte and manifest. NULL belongs
        // only to new native escrow; the legacy unique player slots stay intact.
        String columns = "sale_id, ordinal, display_slot, source_slot, material_key, "
                + "quantity, serialization_version, item_bytes, item_sha256, "
                + "unit_price_cents, line_total_cents";
        List<String> statements = List.of(
                "CREATE TABLE sell_escrow_items_v8_copy AS SELECT " + columns
                        + " FROM sell_escrow_items",
                "DROP TABLE sell_escrow_items",
                table,
                "INSERT INTO sell_escrow_items (" + columns + ") SELECT " + columns
                        + " FROM sell_escrow_items_v8_copy",
                "DROP TABLE sell_escrow_items_v8_copy",
                objects.get("sell_items_immutable_update").sql(),
                objects.get("sell_items_no_delete").sql());
        // A stable order is required because the manifest is also checksummed.
        List<String> target = objects.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(entry -> entry.getKey().equals("sell_escrow_items")
                        ? table : entry.getValue().sql())
                .toList();
        return new MoneySchemaMigration(
                8, "native-sell-independent-escrow-slots", true, statements, target);
    }

    static Map<String, SchemaObject> expectedSchemaObjects() {
        return expectedSchemaObjects(migrations(), LATEST_VERSION);
    }

    static Map<String, SchemaObject> expectedSchemaObjects(
            List<MoneySchemaMigration> migrations,
            int version
    ) {
        Map<String, SchemaObject> objects = new LinkedHashMap<>();
        for (MoneySchemaMigration migration : migrations) {
            if (migration.version() > version) {
                continue;
            }
            List<String> target = migration.targetSchemaStatements();
            if (!target.isEmpty()) {
                objects.clear();
            }
            addSchemaObjects(objects, target.isEmpty() ? migration.statements() : target);
        }
        return Map.copyOf(objects);
    }

    private static void addSchemaObjects(
            Map<String, SchemaObject> objects,
            List<String> statements
    ) {
        for (String statement : statements) {
            Matcher dropped = DROPPED_OBJECT.matcher(statement.strip());
            if (dropped.find()) {
                if (objects.remove(dropped.group(1)) == null) {
                    throw new IllegalStateException("Money migration drops an unknown schema object: "
                            + dropped.group(1));
                }
                continue;
            }
            Matcher matcher = SCHEMA_OBJECT.matcher(statement.strip());
            if (!matcher.find()) {
                continue;
            }
            String name = matcher.group(2);
            SchemaObject previous = objects.put(
                    name,
                    new SchemaObject(
                            matcher.group(1).toLowerCase(java.util.Locale.ROOT),
                            statement));
            if (previous != null) {
                throw new IllegalStateException("Duplicate expected Money schema object: " + name);
            }
        }
    }

    record SchemaObject(String type, String sql) {
    }
}
