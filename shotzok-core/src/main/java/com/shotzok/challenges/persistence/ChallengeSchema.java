package com.shotzok.challenges.persistence;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Map;

final class ChallengeSchema {
    static final int APPLICATION_ID = 0x53434833;
    static final int LATEST_VERSION = 1;
    static final String MIGRATION_NAME = "phase3_sell_challenges";

    private static final List<String> VERSION_ONE = List.of(
            """
            CREATE TABLE challenge_schema_migrations (
                version INTEGER PRIMARY KEY,
                name TEXT NOT NULL,
                checksum_sha256 BLOB NOT NULL CHECK(length(checksum_sha256) = 32),
                applied_at_ms INTEGER NOT NULL CHECK(applied_at_ms >= 0)
            ) STRICT
            """,
            """
            CREATE TABLE challenge_sell_stream_state (
                singleton INTEGER PRIMARY KEY CHECK(singleton = 1),
                source_database_id TEXT NOT NULL
                    CHECK(length(source_database_id) = 32
                          AND source_database_id NOT GLOB '*[^0-9a-f]*'),
                activation_cutoff INTEGER NOT NULL CHECK(activation_cutoff >= 0),
                cursor_sequence INTEGER NOT NULL CHECK(cursor_sequence >= activation_cutoff),
                source_high_watermark INTEGER NOT NULL
                    CHECK(source_high_watermark >= cursor_sequence),
                state TEXT NOT NULL CHECK(state IN ('READY', 'FAILED')),
                failure_code TEXT NOT NULL DEFAULT '',
                revision INTEGER NOT NULL DEFAULT 0 CHECK(revision >= 0),
                created_at_ms INTEGER NOT NULL CHECK(created_at_ms >= 0),
                updated_at_ms INTEGER NOT NULL CHECK(updated_at_ms >= created_at_ms),
                CHECK((state = 'FAILED' AND length(failure_code) > 0)
                      OR (state = 'READY' AND failure_code = ''))
            ) STRICT
            """,
            """
            CREATE TABLE challenge_cycles (
                cycle_id TEXT PRIMARY KEY,
                reset_epoch INTEGER NOT NULL CHECK(reset_epoch >= 0),
                starts_at_ms INTEGER NOT NULL CHECK(starts_at_ms >= 0),
                ends_at_ms INTEGER NOT NULL CHECK(ends_at_ms > starts_at_ms),
                policy_sha256 BLOB NOT NULL CHECK(length(policy_sha256) = 32),
                snapshot_canonical BLOB NOT NULL,
                snapshot_sha256 BLOB NOT NULL CHECK(length(snapshot_sha256) = 32),
                created_at_ms INTEGER NOT NULL CHECK(created_at_ms >= 0),
                UNIQUE(starts_at_ms, ends_at_ms),
                UNIQUE(snapshot_sha256)
            ) STRICT
            """,
            """
            CREATE TABLE challenge_cycle_definitions (
                cycle_id TEXT NOT NULL
                    REFERENCES challenge_cycles(cycle_id) ON DELETE RESTRICT,
                definition_id TEXT NOT NULL,
                target_cents INTEGER NOT NULL CHECK(target_cents > 0),
                base_xp INTEGER NOT NULL CHECK(base_xp > 0),
                definition_sha256 BLOB NOT NULL CHECK(length(definition_sha256) = 32),
                PRIMARY KEY(cycle_id, definition_id)
            ) STRICT, WITHOUT ROWID
            """,
            """
            CREATE TABLE challenge_definition_materials (
                cycle_id TEXT NOT NULL,
                definition_id TEXT NOT NULL,
                material_key TEXT NOT NULL,
                material_ordinal INTEGER NOT NULL CHECK(material_ordinal >= 0),
                PRIMARY KEY(cycle_id, definition_id, material_key),
                UNIQUE(cycle_id, definition_id, material_ordinal),
                FOREIGN KEY(cycle_id, definition_id)
                    REFERENCES challenge_cycle_definitions(cycle_id, definition_id)
                    ON DELETE RESTRICT
            ) STRICT, WITHOUT ROWID
            """,
            """
            CREATE TABLE challenge_selection_events (
                selection_sequence INTEGER PRIMARY KEY AUTOINCREMENT,
                event_id BLOB NOT NULL UNIQUE CHECK(length(event_id) = 16),
                cycle_id TEXT NOT NULL
                    REFERENCES challenge_cycles(cycle_id) ON DELETE RESTRICT,
                effective_at_ms INTEGER NOT NULL CHECK(effective_at_ms >= 0),
                selection_sha256 BLOB NOT NULL CHECK(length(selection_sha256) = 32),
                snapshot_canonical BLOB NOT NULL,
                snapshot_sha256 BLOB NOT NULL UNIQUE CHECK(length(snapshot_sha256) = 32),
                created_at_ms INTEGER NOT NULL CHECK(created_at_ms >= 0)
            ) STRICT
            """,
            """
            CREATE TABLE challenge_selection_definitions (
                event_id BLOB NOT NULL
                    REFERENCES challenge_selection_events(event_id) ON DELETE RESTRICT,
                cycle_id TEXT NOT NULL,
                definition_id TEXT NOT NULL,
                PRIMARY KEY(event_id, definition_id),
                FOREIGN KEY(cycle_id, definition_id)
                    REFERENCES challenge_cycle_definitions(cycle_id, definition_id)
                    ON DELETE RESTRICT
            ) STRICT, WITHOUT ROWID
            """,
            """
            CREATE TABLE challenge_progress (
                player_uuid BLOB NOT NULL CHECK(length(player_uuid) = 16),
                cycle_id TEXT NOT NULL,
                definition_id TEXT NOT NULL,
                earned_cents INTEGER NOT NULL DEFAULT 0 CHECK(earned_cents >= 0),
                claimed_runs INTEGER NOT NULL DEFAULT 0 CHECK(claimed_runs >= 0),
                pinned INTEGER NOT NULL DEFAULT 0 CHECK(pinned IN (0, 1)),
                revision INTEGER NOT NULL DEFAULT 0 CHECK(revision >= 0),
                created_at_ms INTEGER NOT NULL CHECK(created_at_ms >= 0),
                updated_at_ms INTEGER NOT NULL CHECK(updated_at_ms >= created_at_ms),
                PRIMARY KEY(player_uuid, cycle_id, definition_id),
                FOREIGN KEY(cycle_id, definition_id)
                    REFERENCES challenge_cycle_definitions(cycle_id, definition_id)
                    ON DELETE RESTRICT
            ) STRICT, WITHOUT ROWID
            """,
            """
            CREATE UNIQUE INDEX challenge_one_pin_per_player_cycle
            ON challenge_progress(player_uuid, cycle_id)
            WHERE pinned = 1
            """,
            """
            CREATE TABLE challenge_sell_decisions (
                outbox_sequence INTEGER PRIMARY KEY CHECK(outbox_sequence > 0),
                source_database_id TEXT NOT NULL
                    CHECK(length(source_database_id) = 32
                          AND source_database_id NOT GLOB '*[^0-9a-f]*'),
                event_id BLOB NOT NULL UNIQUE CHECK(length(event_id) = 16),
                receipt_sequence INTEGER NOT NULL CHECK(receipt_sequence > 0),
                sale_id BLOB NOT NULL UNIQUE CHECK(length(sale_id) = 16),
                receipt_id BLOB NOT NULL UNIQUE CHECK(length(receipt_id) = 16),
                money_operation_id BLOB NOT NULL UNIQUE CHECK(length(money_operation_id) = 16),
                player_uuid BLOB NOT NULL CHECK(length(player_uuid) = 16),
                total_cents INTEGER NOT NULL CHECK(total_cents > 0),
                item_manifest_sha256 BLOB NOT NULL CHECK(length(item_manifest_sha256) = 32),
                price_catalog_sha256 TEXT NOT NULL
                    CHECK(length(price_catalog_sha256) = 64
                          AND price_catalog_sha256 NOT GLOB '*[^0-9a-f]*'),
                completed_at_ms INTEGER NOT NULL CHECK(completed_at_ms >= 0),
                receipt_sha256 BLOB NOT NULL CHECK(length(receipt_sha256) = 32),
                observation_canonical BLOB NOT NULL,
                observation_sha256 BLOB NOT NULL CHECK(length(observation_sha256) = 32),
                disposition TEXT NOT NULL CHECK(disposition IN ('APPLIED', 'NO_OP', 'QUARANTINED')),
                reason_code TEXT NOT NULL,
                cycle_id TEXT REFERENCES challenge_cycles(cycle_id) ON DELETE RESTRICT,
                selection_event_id BLOB
                    REFERENCES challenge_selection_events(event_id) ON DELETE RESTRICT,
                decision_canonical BLOB NOT NULL,
                decision_sha256 BLOB NOT NULL CHECK(length(decision_sha256) = 32),
                decided_at_ms INTEGER NOT NULL CHECK(decided_at_ms >= 0),
                CHECK((disposition = 'APPLIED' AND cycle_id IS NOT NULL
                       AND selection_event_id IS NOT NULL)
                      OR disposition != 'APPLIED')
            ) STRICT
            """,
            """
            CREATE TABLE challenge_sell_decision_lines (
                outbox_sequence INTEGER NOT NULL
                    REFERENCES challenge_sell_decisions(outbox_sequence) ON DELETE RESTRICT,
                line_ordinal INTEGER NOT NULL CHECK(line_ordinal >= 0),
                material_key TEXT NOT NULL,
                quantity INTEGER NOT NULL CHECK(quantity > 0),
                subtotal_cents INTEGER NOT NULL CHECK(subtotal_cents > 0),
                PRIMARY KEY(outbox_sequence, line_ordinal),
                UNIQUE(outbox_sequence, material_key)
            ) STRICT, WITHOUT ROWID
            """,
            """
            CREATE TABLE challenge_sell_decision_credits (
                outbox_sequence INTEGER NOT NULL
                    REFERENCES challenge_sell_decisions(outbox_sequence) ON DELETE RESTRICT,
                cycle_id TEXT NOT NULL,
                definition_id TEXT NOT NULL,
                credited_cents INTEGER NOT NULL CHECK(credited_cents > 0),
                earned_before_cents INTEGER NOT NULL CHECK(earned_before_cents >= 0),
                earned_after_cents INTEGER NOT NULL
                    CHECK(earned_after_cents = earned_before_cents + credited_cents),
                PRIMARY KEY(outbox_sequence, definition_id),
                FOREIGN KEY(cycle_id, definition_id)
                    REFERENCES challenge_cycle_definitions(cycle_id, definition_id)
                    ON DELETE RESTRICT
            ) STRICT, WITHOUT ROWID
            """,
            """
            CREATE TABLE challenge_xp_award_heads (
                player_uuid BLOB PRIMARY KEY CHECK(length(player_uuid) = 16),
                last_award_sequence INTEGER NOT NULL CHECK(last_award_sequence > 0),
                last_award_chain_sha256 BLOB NOT NULL
                    CHECK(length(last_award_chain_sha256) = 32),
                revision INTEGER NOT NULL CHECK(revision > 0),
                updated_at_ms INTEGER NOT NULL CHECK(updated_at_ms >= 0)
            ) STRICT, WITHOUT ROWID
            """,
            """
            CREATE TABLE challenge_xp_claims (
                claim_id BLOB PRIMARY KEY CHECK(length(claim_id) = 16),
                player_uuid BLOB NOT NULL CHECK(length(player_uuid) = 16),
                cycle_id TEXT NOT NULL,
                definition_id TEXT NOT NULL,
                claimed_run INTEGER NOT NULL CHECK(claimed_run > 0),
                award_sequence INTEGER NOT NULL CHECK(award_sequence > 0),
                previous_award_chain_sha256 BLOB NOT NULL
                    CHECK(length(previous_award_chain_sha256) = 32),
                award_chain_sha256 BLOB NOT NULL UNIQUE
                    CHECK(length(award_chain_sha256) = 32),
                base_xp INTEGER NOT NULL CHECK(base_xp > 0),
                adjusted_xp INTEGER NOT NULL CHECK(adjusted_xp > 0),
                adjustment_sha256 BLOB NOT NULL CHECK(length(adjustment_sha256) = 32),
                request_canonical BLOB NOT NULL,
                request_sha256 BLOB NOT NULL CHECK(length(request_sha256) = 32),
                state TEXT NOT NULL CHECK(state IN ('PREPARED', 'ACKED', 'QUARANTINED')),
                award_operation_id BLOB UNIQUE
                    CHECK(award_operation_id IS NULL OR length(award_operation_id) = 16),
                award_receipt_sha256 BLOB
                    CHECK(award_receipt_sha256 IS NULL OR length(award_receipt_sha256) = 32),
                failure_code TEXT NOT NULL DEFAULT '',
                revision INTEGER NOT NULL DEFAULT 0 CHECK(revision >= 0),
                prepared_at_ms INTEGER NOT NULL CHECK(prepared_at_ms >= 0),
                acknowledged_at_ms INTEGER CHECK(acknowledged_at_ms >= prepared_at_ms),
                updated_at_ms INTEGER NOT NULL CHECK(updated_at_ms >= prepared_at_ms),
                UNIQUE(player_uuid, award_sequence),
                UNIQUE(player_uuid, cycle_id, definition_id, claimed_run),
                FOREIGN KEY(cycle_id, definition_id)
                    REFERENCES challenge_cycle_definitions(cycle_id, definition_id)
                    ON DELETE RESTRICT,
                CHECK((state = 'ACKED' AND award_operation_id IS NOT NULL
                       AND award_receipt_sha256 IS NOT NULL
                       AND acknowledged_at_ms IS NOT NULL
                       AND failure_code = '')
                      OR (state != 'ACKED' AND award_operation_id IS NULL
                          AND award_receipt_sha256 IS NULL
                          AND acknowledged_at_ms IS NULL))
            ) STRICT, WITHOUT ROWID
            """,
            """
            CREATE UNIQUE INDEX challenge_one_inflight_claim_per_player
            ON challenge_xp_claims(player_uuid)
            WHERE state = 'PREPARED'
            """,
            """
            CREATE TABLE challenge_xp_claim_attempts (
                attempt_sequence INTEGER PRIMARY KEY AUTOINCREMENT,
                requested_claim_id BLOB NOT NULL CHECK(length(requested_claim_id) = 16),
                persisted_claim_id BLOB CHECK(
                    persisted_claim_id IS NULL OR length(persisted_claim_id) = 16),
                player_uuid BLOB CHECK(player_uuid IS NULL OR length(player_uuid) = 16),
                attempt_kind TEXT NOT NULL CHECK(attempt_kind IN ('PREPARE', 'ACK')),
                result_code TEXT NOT NULL,
                payload_sha256 BLOB NOT NULL CHECK(length(payload_sha256) = 32),
                attempted_at_ms INTEGER NOT NULL CHECK(attempted_at_ms >= 0)
            ) STRICT
            """,
            """
            CREATE TABLE challenge_player_reset_intents (
                reset_id BLOB PRIMARY KEY CHECK(length(reset_id) = 16),
                player_uuid BLOB NOT NULL CHECK(length(player_uuid) = 16),
                source_database_id TEXT NOT NULL
                    CHECK(length(source_database_id) = 32
                          AND source_database_id NOT GLOB '*[^0-9a-f]*'),
                outbox_cutoff INTEGER NOT NULL CHECK(outbox_cutoff >= 0),
                state TEXT NOT NULL CHECK(state IN ('PREPARED', 'COMPLETED')),
                created_at_ms INTEGER NOT NULL CHECK(created_at_ms >= 0),
                completion_cursor INTEGER CHECK(
                    completion_cursor IS NULL OR completion_cursor >= 0),
                completed_at_ms INTEGER CHECK(completed_at_ms IS NULL
                    OR completed_at_ms >= created_at_ms),
                CHECK((state = 'PREPARED' AND completion_cursor IS NULL
                       AND completed_at_ms IS NULL)
                    OR (state = 'COMPLETED' AND completion_cursor IS NOT NULL
                        AND completed_at_ms IS NOT NULL))
            ) STRICT, WITHOUT ROWID
            """,
            """
            CREATE UNIQUE INDEX challenge_one_prepared_reset_per_player
            ON challenge_player_reset_intents(player_uuid)
            WHERE state = 'PREPARED'
            """,
            """
            CREATE TABLE challenge_player_resets (
                reset_sequence INTEGER PRIMARY KEY AUTOINCREMENT,
                reset_id BLOB NOT NULL UNIQUE CHECK(length(reset_id) = 16),
                player_uuid BLOB NOT NULL CHECK(length(player_uuid) = 16),
                affected_progress_rows INTEGER NOT NULL
                    CHECK(affected_progress_rows >= 0),
                discarded_cents INTEGER NOT NULL CHECK(discarded_cents >= 0),
                reset_at_ms INTEGER NOT NULL CHECK(reset_at_ms >= 0),
                UNIQUE(reset_sequence, player_uuid),
                FOREIGN KEY(reset_id)
                    REFERENCES challenge_player_reset_intents(reset_id)
                    ON DELETE RESTRICT
            ) STRICT
            """,
            """
            CREATE TABLE challenge_player_reset_rows (
                reset_sequence INTEGER NOT NULL,
                player_uuid BLOB NOT NULL CHECK(length(player_uuid) = 16),
                cycle_id TEXT NOT NULL,
                definition_id TEXT NOT NULL,
                earned_before_cents INTEGER NOT NULL CHECK(earned_before_cents >= 0),
                claimed_runs_at_reset INTEGER NOT NULL
                    CHECK(claimed_runs_at_reset >= 0),
                target_cents INTEGER NOT NULL CHECK(target_cents > 0),
                earned_after_cents INTEGER NOT NULL CHECK(earned_after_cents >= 0),
                preserved_post_cutoff_cents INTEGER NOT NULL
                    CHECK(preserved_post_cutoff_cents >= 0),
                discarded_cents INTEGER NOT NULL
                    CHECK(discarded_cents = earned_before_cents - earned_after_cents),
                PRIMARY KEY(reset_sequence, cycle_id, definition_id),
                FOREIGN KEY(reset_sequence, player_uuid)
                    REFERENCES challenge_player_resets(reset_sequence, player_uuid)
                    ON DELETE RESTRICT,
                FOREIGN KEY(cycle_id, definition_id)
                    REFERENCES challenge_cycle_definitions(cycle_id, definition_id)
                    ON DELETE RESTRICT,
                CHECK(earned_after_cents <= earned_before_cents),
                CHECK(earned_after_cents =
                    claimed_runs_at_reset * target_cents
                    + preserved_post_cutoff_cents)
            ) STRICT, WITHOUT ROWID
            """,
            """
            CREATE INDEX challenge_cycle_window_lookup
            ON challenge_cycles(starts_at_ms, ends_at_ms)
            """,
            """
            CREATE INDEX challenge_selection_time_lookup
            ON challenge_selection_events(cycle_id, effective_at_ms DESC, selection_sequence DESC)
            """,
            """
            CREATE INDEX challenge_decision_player_lookup
            ON challenge_sell_decisions(player_uuid, outbox_sequence)
            """,
            """
            CREATE INDEX challenge_claim_player_lookup
            ON challenge_xp_claims(player_uuid, award_sequence)
            """,
            """
            CREATE TRIGGER challenge_stream_identity_immutable
            BEFORE UPDATE OF source_database_id, activation_cutoff
            ON challenge_sell_stream_state
            BEGIN
                SELECT RAISE(ABORT, 'Challenge source identity and activation cutoff are immutable');
            END
            """,
            """
            CREATE TRIGGER challenge_stream_cursor_monotonic
            BEFORE UPDATE OF cursor_sequence, source_high_watermark
            ON challenge_sell_stream_state
            WHEN NEW.cursor_sequence < OLD.cursor_sequence
                 OR NEW.source_high_watermark < OLD.source_high_watermark
            BEGIN
                SELECT RAISE(ABORT, 'Challenge source positions cannot regress');
            END
            """,
            """
            CREATE TRIGGER challenge_cycle_no_overlap
            BEFORE INSERT ON challenge_cycles
            WHEN EXISTS (
                SELECT 1 FROM challenge_cycles existing
                WHERE NEW.starts_at_ms < existing.ends_at_ms
                  AND existing.starts_at_ms < NEW.ends_at_ms
            )
            BEGIN
                SELECT RAISE(ABORT, 'Challenge cycle windows cannot overlap');
            END
            """,
            """
            CREATE TRIGGER challenge_cycle_immutable_update
            BEFORE UPDATE ON challenge_cycles
            BEGIN
                SELECT RAISE(ABORT, 'Challenge cycle snapshots are immutable');
            END
            """,
            """
            CREATE TRIGGER challenge_cycle_immutable_delete
            BEFORE DELETE ON challenge_cycles
            BEGIN
                SELECT RAISE(ABORT, 'Challenge cycle snapshots cannot be deleted');
            END
            """,
            """
            CREATE TRIGGER challenge_definition_immutable_update
            BEFORE UPDATE ON challenge_cycle_definitions
            BEGIN
                SELECT RAISE(ABORT, 'Challenge definitions are immutable');
            END
            """,
            """
            CREATE TRIGGER challenge_definition_immutable_delete
            BEFORE DELETE ON challenge_cycle_definitions
            BEGIN
                SELECT RAISE(ABORT, 'Challenge definitions cannot be deleted');
            END
            """,
            """
            CREATE TRIGGER challenge_definition_material_immutable_update
            BEFORE UPDATE ON challenge_definition_materials
            BEGIN
                SELECT RAISE(ABORT, 'Challenge definition materials are immutable');
            END
            """,
            """
            CREATE TRIGGER challenge_definition_material_immutable_delete
            BEFORE DELETE ON challenge_definition_materials
            BEGIN
                SELECT RAISE(ABORT, 'Challenge definition materials cannot be deleted');
            END
            """,
            """
            CREATE TRIGGER challenge_selection_window
            BEFORE INSERT ON challenge_selection_events
            WHEN NOT EXISTS (
                SELECT 1 FROM challenge_cycles cycle
                WHERE cycle.cycle_id = NEW.cycle_id
                  AND NEW.effective_at_ms >= cycle.starts_at_ms
                  AND NEW.effective_at_ms < cycle.ends_at_ms
            )
            BEGIN
                SELECT RAISE(ABORT, 'Challenge selection is outside its cycle window');
            END
            """,
            """
            CREATE TRIGGER challenge_selection_definition_cycle
            BEFORE INSERT ON challenge_selection_definitions
            WHEN NOT EXISTS (
                SELECT 1 FROM challenge_selection_events selection
                WHERE selection.event_id = NEW.event_id
                  AND selection.cycle_id = NEW.cycle_id
            )
            BEGIN
                SELECT RAISE(ABORT, 'Challenge selection definition cycle mismatch');
            END
            """,
            """
            CREATE TRIGGER challenge_selection_immutable_update
            BEFORE UPDATE ON challenge_selection_events
            BEGIN
                SELECT RAISE(ABORT, 'Challenge selection events are append-only');
            END
            """,
            """
            CREATE TRIGGER challenge_selection_immutable_delete
            BEFORE DELETE ON challenge_selection_events
            BEGIN
                SELECT RAISE(ABORT, 'Challenge selection events cannot be deleted');
            END
            """,
            """
            CREATE TRIGGER challenge_selection_definition_immutable_update
            BEFORE UPDATE ON challenge_selection_definitions
            BEGIN
                SELECT RAISE(ABORT, 'Challenge selection definitions are append-only');
            END
            """,
            """
            CREATE TRIGGER challenge_selection_definition_immutable_delete
            BEFORE DELETE ON challenge_selection_definitions
            BEGIN
                SELECT RAISE(ABORT, 'Challenge selection definitions cannot be deleted');
            END
            """,
            """
            CREATE TRIGGER challenge_decision_immutable_update
            BEFORE UPDATE ON challenge_sell_decisions
            BEGIN
                SELECT RAISE(ABORT, 'Challenge receipt decisions are immutable');
            END
            """,
            """
            CREATE TRIGGER challenge_decision_immutable_delete
            BEFORE DELETE ON challenge_sell_decisions
            BEGIN
                SELECT RAISE(ABORT, 'Challenge receipt decisions cannot be deleted');
            END
            """,
            """
            CREATE TRIGGER challenge_decision_line_immutable_update
            BEFORE UPDATE ON challenge_sell_decision_lines
            BEGIN
                SELECT RAISE(ABORT, 'Challenge receipt lines are immutable');
            END
            """,
            """
            CREATE TRIGGER challenge_decision_line_immutable_delete
            BEFORE DELETE ON challenge_sell_decision_lines
            BEGIN
                SELECT RAISE(ABORT, 'Challenge receipt lines cannot be deleted');
            END
            """,
            """
            CREATE TRIGGER challenge_decision_credit_immutable_update
            BEFORE UPDATE ON challenge_sell_decision_credits
            BEGIN
                SELECT RAISE(ABORT, 'Challenge receipt credits are immutable');
            END
            """,
            """
            CREATE TRIGGER challenge_decision_credit_cycle
            BEFORE INSERT ON challenge_sell_decision_credits
            WHEN NOT EXISTS (
                SELECT 1 FROM challenge_sell_decisions decision
                WHERE decision.outbox_sequence = NEW.outbox_sequence
                  AND decision.cycle_id = NEW.cycle_id
                  AND decision.disposition = 'APPLIED'
            )
            BEGIN
                SELECT RAISE(ABORT, 'Challenge decision credit cycle mismatch');
            END
            """,
            """
            CREATE TRIGGER challenge_decision_credit_immutable_delete
            BEFORE DELETE ON challenge_sell_decision_credits
            BEGIN
                SELECT RAISE(ABORT, 'Challenge receipt credits cannot be deleted');
            END
            """,
            """
            CREATE TRIGGER challenge_claim_identity_immutable
            BEFORE UPDATE ON challenge_xp_claims
            WHEN NEW.claim_id != OLD.claim_id
              OR NEW.player_uuid != OLD.player_uuid
              OR NEW.cycle_id != OLD.cycle_id
              OR NEW.definition_id != OLD.definition_id
              OR NEW.claimed_run != OLD.claimed_run
              OR NEW.award_sequence != OLD.award_sequence
              OR NEW.previous_award_chain_sha256 != OLD.previous_award_chain_sha256
              OR NEW.award_chain_sha256 != OLD.award_chain_sha256
              OR NEW.base_xp != OLD.base_xp
              OR NEW.adjusted_xp != OLD.adjusted_xp
              OR NEW.adjustment_sha256 != OLD.adjustment_sha256
              OR NEW.request_canonical != OLD.request_canonical
              OR NEW.request_sha256 != OLD.request_sha256
              OR NEW.prepared_at_ms != OLD.prepared_at_ms
            BEGIN
                SELECT RAISE(ABORT, 'Challenge claim identity is immutable');
            END
            """,
            """
            CREATE TRIGGER challenge_claim_transition
            BEFORE UPDATE OF state ON challenge_xp_claims
            WHEN OLD.state != 'PREPARED'
              OR NEW.state NOT IN ('ACKED', 'QUARANTINED')
            BEGIN
                SELECT RAISE(ABORT, 'Invalid Challenge claim state transition');
            END
            """,
            """
            CREATE TRIGGER challenge_claim_no_delete
            BEFORE DELETE ON challenge_xp_claims
            BEGIN
                SELECT RAISE(ABORT, 'Challenge claim history cannot be deleted');
            END
            """,
            """
            CREATE TRIGGER challenge_award_head_monotonic
            BEFORE UPDATE ON challenge_xp_award_heads
            WHEN NEW.last_award_sequence != OLD.last_award_sequence + 1
              OR NEW.revision != OLD.revision + 1
              OR NEW.updated_at_ms < OLD.updated_at_ms
            BEGIN
                SELECT RAISE(ABORT, 'Challenge award head must advance monotonically');
            END
            """,
            """
            CREATE TRIGGER challenge_award_head_no_delete
            BEFORE DELETE ON challenge_xp_award_heads
            BEGIN
                SELECT RAISE(ABORT, 'Challenge award heads cannot be deleted');
            END
            """,
            """
            CREATE TRIGGER challenge_claimed_runs_single_step
            BEFORE UPDATE OF claimed_runs ON challenge_progress
            WHEN NEW.claimed_runs != OLD.claimed_runs
              AND NEW.claimed_runs != OLD.claimed_runs + 1
            BEGIN
                SELECT RAISE(ABORT, 'Challenge claimed runs must advance one at a time');
            END
            """,
            """
            CREATE TRIGGER challenge_claim_attempt_immutable_update
            BEFORE UPDATE ON challenge_xp_claim_attempts
            BEGIN
                SELECT RAISE(ABORT, 'Challenge claim attempts are append-only');
            END
            """,
            """
            CREATE TRIGGER challenge_claim_attempt_immutable_delete
            BEFORE DELETE ON challenge_xp_claim_attempts
            BEGIN
                SELECT RAISE(ABORT, 'Challenge claim attempts cannot be deleted');
            END
            """,
            """
            CREATE TRIGGER challenge_player_reset_intent_transition
            BEFORE UPDATE ON challenge_player_reset_intents
            WHEN NEW.reset_id != OLD.reset_id
              OR NEW.player_uuid != OLD.player_uuid
              OR NEW.source_database_id != OLD.source_database_id
              OR NEW.outbox_cutoff != OLD.outbox_cutoff
              OR NEW.created_at_ms != OLD.created_at_ms
              OR OLD.state != 'PREPARED'
              OR NEW.state != 'COMPLETED'
              OR OLD.completion_cursor IS NOT NULL
              OR NEW.completion_cursor IS NULL
              OR OLD.completed_at_ms IS NOT NULL
              OR NEW.completed_at_ms IS NULL
            BEGIN
                SELECT RAISE(ABORT, 'Illegal Challenge player reset transition');
            END
            """,
            """
            CREATE TRIGGER challenge_player_reset_intent_immutable_delete
            BEFORE DELETE ON challenge_player_reset_intents
            BEGIN
                SELECT RAISE(ABORT, 'Challenge player reset intents cannot be deleted');
            END
            """,
            """
            CREATE TRIGGER challenge_player_reset_immutable_update
            BEFORE UPDATE ON challenge_player_resets
            BEGIN
                SELECT RAISE(ABORT, 'Challenge player reset audit is append-only');
            END
            """,
            """
            CREATE TRIGGER challenge_player_reset_immutable_delete
            BEFORE DELETE ON challenge_player_resets
            BEGIN
                SELECT RAISE(ABORT, 'Challenge player reset audit cannot be deleted');
            END
            """,
            """
            CREATE TRIGGER challenge_player_reset_row_immutable_update
            BEFORE UPDATE ON challenge_player_reset_rows
            BEGIN
                SELECT RAISE(ABORT, 'Challenge player reset rows are append-only');
            END
            """,
            """
            CREATE TRIGGER challenge_player_reset_row_immutable_delete
            BEFORE DELETE ON challenge_player_reset_rows
            BEGIN
                SELECT RAISE(ABORT, 'Challenge player reset rows cannot be deleted');
            END
            """
    );

    private static final Map<String, String> REQUIRED_OBJECTS = Map.ofEntries(
            Map.entry("challenge_schema_migrations", "table"),
            Map.entry("challenge_sell_stream_state", "table"),
            Map.entry("challenge_cycles", "table"),
            Map.entry("challenge_cycle_definitions", "table"),
            Map.entry("challenge_definition_materials", "table"),
            Map.entry("challenge_selection_events", "table"),
            Map.entry("challenge_selection_definitions", "table"),
            Map.entry("challenge_progress", "table"),
            Map.entry("challenge_sell_decisions", "table"),
            Map.entry("challenge_sell_decision_lines", "table"),
            Map.entry("challenge_sell_decision_credits", "table"),
            Map.entry("challenge_xp_award_heads", "table"),
            Map.entry("challenge_xp_claims", "table"),
            Map.entry("challenge_xp_claim_attempts", "table"),
            Map.entry("challenge_player_reset_intents", "table"),
            Map.entry("challenge_player_resets", "table"),
            Map.entry("challenge_player_reset_rows", "table"),
            Map.entry("challenge_one_pin_per_player_cycle", "index"),
            Map.entry("challenge_one_inflight_claim_per_player", "index"),
            Map.entry("challenge_one_prepared_reset_per_player", "index"),
            Map.entry("challenge_cycle_window_lookup", "index"),
            Map.entry("challenge_selection_time_lookup", "index"),
            Map.entry("challenge_decision_player_lookup", "index"),
            Map.entry("challenge_claim_player_lookup", "index"),
            Map.entry("challenge_stream_identity_immutable", "trigger"),
            Map.entry("challenge_stream_cursor_monotonic", "trigger"),
            Map.entry("challenge_cycle_no_overlap", "trigger"),
            Map.entry("challenge_cycle_immutable_update", "trigger"),
            Map.entry("challenge_cycle_immutable_delete", "trigger"),
            Map.entry("challenge_definition_immutable_update", "trigger"),
            Map.entry("challenge_definition_immutable_delete", "trigger"),
            Map.entry("challenge_definition_material_immutable_update", "trigger"),
            Map.entry("challenge_definition_material_immutable_delete", "trigger"),
            Map.entry("challenge_selection_window", "trigger"),
            Map.entry("challenge_selection_definition_cycle", "trigger"),
            Map.entry("challenge_selection_immutable_update", "trigger"),
            Map.entry("challenge_selection_immutable_delete", "trigger"),
            Map.entry("challenge_selection_definition_immutable_update", "trigger"),
            Map.entry("challenge_selection_definition_immutable_delete", "trigger"),
            Map.entry("challenge_decision_immutable_update", "trigger"),
            Map.entry("challenge_decision_immutable_delete", "trigger"),
            Map.entry("challenge_decision_line_immutable_update", "trigger"),
            Map.entry("challenge_decision_line_immutable_delete", "trigger"),
            Map.entry("challenge_decision_credit_immutable_update", "trigger"),
            Map.entry("challenge_decision_credit_cycle", "trigger"),
            Map.entry("challenge_decision_credit_immutable_delete", "trigger"),
            Map.entry("challenge_claim_identity_immutable", "trigger"),
            Map.entry("challenge_claim_transition", "trigger"),
            Map.entry("challenge_claim_no_delete", "trigger"),
            Map.entry("challenge_award_head_monotonic", "trigger"),
            Map.entry("challenge_award_head_no_delete", "trigger"),
            Map.entry("challenge_claimed_runs_single_step", "trigger"),
            Map.entry("challenge_claim_attempt_immutable_update", "trigger"),
            Map.entry("challenge_claim_attempt_immutable_delete", "trigger"),
            Map.entry("challenge_player_reset_intent_transition", "trigger"),
            Map.entry("challenge_player_reset_intent_immutable_delete", "trigger"),
            Map.entry("challenge_player_reset_immutable_update", "trigger"),
            Map.entry("challenge_player_reset_immutable_delete", "trigger"),
            Map.entry("challenge_player_reset_row_immutable_update", "trigger"),
            Map.entry("challenge_player_reset_row_immutable_delete", "trigger")
    );

    private ChallengeSchema() {
    }

    static List<String> versionOneStatements() {
        return VERSION_ONE;
    }

    static Map<String, String> requiredObjects() {
        return REQUIRED_OBJECTS;
    }

    static byte[] checksum() {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (DataOutputStream output = new DataOutputStream(bytes)) {
                output.writeInt(LATEST_VERSION);
                write(output, MIGRATION_NAME);
                output.writeInt(VERSION_ONE.size());
                for (String statement : VERSION_ONE) {
                    write(output, statement);
                }
            }
            return MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray());
        } catch (IOException | NoSuchAlgorithmException exception) {
            throw new IllegalStateException("Could not hash Challenge schema.", exception);
        }
    }

    private static void write(DataOutputStream output, String value) throws IOException {
        byte[] encoded = value.getBytes(StandardCharsets.UTF_8);
        output.writeInt(encoded.length);
        output.write(encoded);
    }
}
