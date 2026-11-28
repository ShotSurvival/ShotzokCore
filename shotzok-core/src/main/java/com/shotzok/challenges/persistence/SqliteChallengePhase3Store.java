package com.shotzok.challenges.persistence;

import com.shotzok.challenges.phase3.ChallengeClaimAcknowledgement;
import com.shotzok.challenges.phase3.ChallengeClaimRequest;
import com.shotzok.challenges.phase3.ChallengeClaimResult;
import com.shotzok.challenges.phase3.ChallengeClaimSnapshot;
import com.shotzok.challenges.phase3.ChallengeClaimState;
import com.shotzok.challenges.phase3.ChallengeCycleSnapshot;
import com.shotzok.challenges.phase3.ChallengeDecisionCredit;
import com.shotzok.challenges.phase3.ChallengeIntegrityReport;
import com.shotzok.challenges.phase3.ChallengeMutationResult;
import com.shotzok.challenges.phase3.ChallengePhase3Config;
import com.shotzok.challenges.phase3.ChallengePhase3State;
import com.shotzok.challenges.phase3.ChallengePhase3Status;
import com.shotzok.challenges.phase3.ChallengePlayerResetSnapshot;
import com.shotzok.challenges.phase3.ChallengeProgressSnapshot;
import com.shotzok.challenges.phase3.ChallengeReceiptDecision;
import com.shotzok.challenges.phase3.ChallengeReceiptDisposition;
import com.shotzok.challenges.phase3.ChallengeSelectionEvent;
import com.shotzok.challenges.phase3.ChallengeSellDefinition;
import com.shotzok.challenges.phase3.ChallengeStreamStateSnapshot;
import com.shotzok.economy.sell.CompletedSellOutboxEvent;
import com.shotzok.economy.sell.CompletedSellReceipt;
import com.shotzok.economy.sell.CompletedSellStreamHead;
import com.shotzok.economy.money.MoneyAmount;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteOpenMode;

final class SqliteChallengePhase3Store {
    private static final String WATERMARK_REGRESSION =
            "SOURCE_HIGH_WATERMARK_REGRESSION";

    private final Path dataRoot;
    private final Path databasePath;
    private final Path backupDirectory;
    private final ChallengePhase3Config config;
    private final Logger logger;
    private final Clock clock;
    private final ChallengeStoreFaultInjector faultInjector;
    private final ChallengePayloadCodec codec = new ChallengePayloadCodec();

    private Connection connection;
    /** Set by the first successful bind after open; only the store executor touches it. */
    private boolean sourceVerifiedSinceOpen;
    private FileChannel lockChannel;
    private FileLock processLock;

    SqliteChallengePhase3Store(
            Path shotzokCoreDataFolder,
            ChallengePhase3Config config,
            Logger logger,
            Clock clock,
            ChallengeStoreFaultInjector faultInjector
    ) {
        this.dataRoot = shotzokCoreDataFolder.toAbsolutePath().normalize();
        this.databasePath = dataRoot
                .resolve("data")
                .resolve("challenges")
                .resolve("sell-challenges-keys.db")
                .normalize();
        this.backupDirectory = dataRoot
                .resolve("backups")
                .resolve("challenges")
                .normalize();
        this.config = Objects.requireNonNull(config, "config");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.faultInjector = Objects.requireNonNull(faultInjector, "faultInjector");
        if (!databasePath.startsWith(dataRoot) || !backupDirectory.startsWith(dataRoot)) {
            throw new IllegalArgumentException("Challenge persistence paths escaped data root.");
        }
    }

    Path databasePath() {
        return databasePath;
    }

    ChallengeIntegrityReport open() throws ChallengeStoreException {
        try {
            faultInjector.at(ChallengeStoreFaultInjector.FaultPoint.BEFORE_OPEN);
            Class.forName("org.sqlite.JDBC");
            boolean newDatabase = preparePathsAndLock();
            faultInjector.at(ChallengeStoreFaultInjector.FaultPoint.AFTER_PROCESS_LOCK);
            if (!newDatabase) {
                preflightExistingDatabase();
            }
            connection = openConnection(newDatabase);
            sqliteIntegrityCheck(connection);
            new ChallengeSchemaMigrator(
                    new ChallengeBackupManager(
                            backupDirectory,
                            config.backupRetentionCount(),
                            clock),
                    clock)
                    .migrate(connection, newDatabase);
            ChallengeIntegrityReport report = integrityReport();
            if (!report.healthy()) {
                throw new SQLException(
                        "Challenge semantic integrity failed: "
                                + String.join("; ", report.violations()));
            }
            return report;
        } catch (ChallengeStoreException exception) {
            closeAfterFailure(exception);
            throw exception;
        } catch (ClassNotFoundException | SQLException | IOException
                 | RuntimeException | LinkageError exception) {
            closeAfterFailure(exception);
            throw failure(
                    "Could not establish isolated Challenge storage.",
                    exception,
                    true,
                    "STARTUP_INTEGRITY_FAILURE");
        }
    }

    ChallengeStreamStateSnapshot bindSource(
            CompletedSellStreamHead sourceHead,
            long activationCutoff
    ) throws ChallengeStoreException {
        Objects.requireNonNull(sourceHead, "sourceHead");
        if (activationCutoff < 0L || activationCutoff > sourceHead.highWatermark()) {
            throw new IllegalArgumentException(
                    "Challenge activation cutoff must be within the source stream.");
        }
        ChallengeStreamStateSnapshot bound = transaction("bind Challenge source", () -> {
            StoredStreamState existing = storedStreamState();
            long now = now();
            if (existing == null) {
                try (PreparedStatement statement = connection.prepareStatement(
                        """
                        INSERT INTO challenge_sell_stream_state(
                            singleton, source_database_id, activation_cutoff,
                            cursor_sequence, source_high_watermark, state,
                            failure_code, revision, created_at_ms, updated_at_ms
                        ) VALUES (1, ?, ?, ?, ?, 'READY', '', 0, ?, ?)
                        """)) {
                    statement.setString(1, sourceHead.sourceDatabaseId());
                    statement.setLong(2, activationCutoff);
                    statement.setLong(3, activationCutoff);
                    statement.setLong(4, sourceHead.highWatermark());
                    statement.setLong(5, now);
                    statement.setLong(6, now);
                    ChallengeSql.requireOne(statement.executeUpdate(), "bind Challenge source");
                }
                return requireStreamState();
            }
            String failureCode = "";
            if (!existing.sourceDatabaseId().equals(sourceHead.sourceDatabaseId())) {
                failureCode = "SOURCE_DATABASE_IDENTITY_CONFLICT";
            } else if (existing.activationCutoff() != activationCutoff) {
                failureCode = "SOURCE_ACTIVATION_CUTOFF_CONFLICT";
            } else if (sourceHead.highWatermark() < existing.sourceHighWatermark()
                    || sourceHead.highWatermark() < existing.cursor()
                    || (!sourceVerifiedSinceOpen
                    && sourceHead.highWatermark() < latestResetCutoff(
                    existing.sourceDatabaseId()))) {
                /*
                 * Reset cutoffs are real Money heads kept on their own intent
                 * rows, so the first bind after opening (startup, before any
                 * reset can race it) also proves Money was not restored below
                 * them. Later binds come from the consumer, which may legally
                 * hold a head older than a reset that prepared meanwhile.
                 */
                failureCode = WATERMARK_REGRESSION;
            }
            if (!failureCode.isEmpty()) {
                failStream(failureCode, now);
                return requireStreamState();
            }
            if ("FAILED".equals(existing.state())
                    && WATERMARK_REGRESSION.equals(existing.failureCode())) {
                /*
                 * Before the reset fix, preparePlayerReset raised this shared
                 * watermark to its own newer Money head, and a consumer page
                 * holding an older (still valid) head then failed the stream
                 * durably with exactly this code. Nothing was consumed wrongly:
                 * the transaction that recorded the failure wrote no decision.
                 * The checks above already proved the same source identity and
                 * activation cutoff and a head at or above both the cursor and
                 * the watermark, so that benign failure is re-armed. Every
                 * other failure code stays FAILED for a reviewed intervention.
                 */
                try (PreparedStatement statement = connection.prepareStatement(
                        """
                        UPDATE challenge_sell_stream_state
                        SET state = 'READY', failure_code = '',
                            source_high_watermark =
                                MAX(source_high_watermark, ?),
                            revision = revision + 1, updated_at_ms = ?
                        WHERE singleton = 1 AND state = 'FAILED'
                          AND failure_code = ?
                        """)) {
                    statement.setLong(1, sourceHead.highWatermark());
                    statement.setLong(2, now);
                    statement.setString(3, WATERMARK_REGRESSION);
                    ChallengeSql.requireOne(
                            statement.executeUpdate(),
                            "re-arm Challenge source after benign watermark failure");
                }
                logger.warning(
                        "Re-armed the Challenge sell stream that had failed with "
                                + WATERMARK_REGRESSION + ": the Money head "
                                + sourceHead.highWatermark()
                                + " is at or above the durable cursor "
                                + existing.cursor() + " and watermark "
                                + existing.sourceHighWatermark()
                                + ", so the failure was the reset/consumer "
                                + "watermark race, not a source regression.");
                return requireStreamState();
            }
            if ("READY".equals(existing.state())
                    && sourceHead.highWatermark() > existing.sourceHighWatermark()) {
                try (PreparedStatement statement = connection.prepareStatement(
                        """
                        UPDATE challenge_sell_stream_state
                        SET source_high_watermark = MAX(source_high_watermark, ?),
                            revision = revision + 1,
                            updated_at_ms = ?
                        WHERE singleton = 1 AND state = 'READY'
                        """)) {
                    statement.setLong(1, sourceHead.highWatermark());
                    statement.setLong(2, now);
                    ChallengeSql.requireOne(
                            statement.executeUpdate(),
                            "refresh Challenge source high watermark");
                }
            }
            return requireStreamState();
        });
        if (bound.state() == ChallengePhase3State.READY) {
            sourceVerifiedSinceOpen = true;
        }
        return bound;
    }

    private long latestResetCutoff(String sourceDatabaseId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT COALESCE(MAX(outbox_cutoff), 0)
                FROM challenge_player_reset_intents
                WHERE source_database_id = ?
                """)) {
            statement.setString(1, sourceDatabaseId);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    throw new SQLException(
                            "Challenge reset cutoff query returned no result.");
                }
                return result.getLong(1);
            }
        }
    }

    Optional<ChallengeStreamStateSnapshot> streamState() throws ChallengeStoreException {
        ensureOpen();
        try {
            StoredStreamState state = storedStreamState();
            return state == null ? Optional.empty() : Optional.of(toSnapshot(state));
        } catch (SQLException | IllegalArgumentException exception) {
            throw failure(
                    "Could not read Challenge source state.",
                    exception,
                    true,
                    "STREAM_STATE_CORRUPT");
        }
    }

    ChallengeMutationResult installCycle(ChallengeCycleSnapshot cycle)
            throws ChallengeStoreException {
        Objects.requireNonNull(cycle, "cycle");
        byte[] canonical = codec.cycleCanonical(cycle);
        byte[] hash = codec.sha256(canonical);
        return transaction(
                "install Challenge cycle",
                () -> installCycleInTransaction(cycle, canonical, hash));
    }

    private ChallengeMutationResult installCycleInTransaction(
            ChallengeCycleSnapshot cycle,
            byte[] canonical,
            byte[] hash
    ) throws SQLException {
            try (PreparedStatement statement = connection.prepareStatement(
                    """
                    SELECT snapshot_canonical, snapshot_sha256
                    FROM challenge_cycles
                    WHERE cycle_id = ?
                    """)) {
                statement.setString(1, cycle.cycleId());
                try (ResultSet result = statement.executeQuery()) {
                    if (result.next()) {
                        boolean exact = Arrays.equals(canonical, result.getBytes(1))
                                && MessageDigest.isEqual(hash, result.getBytes(2));
                        return mutation(
                                exact
                                        ? ChallengePhase3Status.ALREADY_APPLIED
                                        : ChallengePhase3Status.CONFLICT,
                                exact ? "" : "CYCLE_ID_CONFLICT");
                    }
                }
            }
            try (PreparedStatement statement = connection.prepareStatement(
                    """
                    SELECT COUNT(*)
                    FROM challenge_cycles
                    WHERE ? < ends_at_ms AND starts_at_ms < ?
                    """)) {
                statement.setLong(1, cycle.startInclusive().toEpochMilli());
                statement.setLong(2, cycle.endExclusive().toEpochMilli());
                try (ResultSet result = statement.executeQuery()) {
                    if (!result.next() || result.getLong(1) != 0L) {
                        return mutation(
                                ChallengePhase3Status.CONFLICT,
                                "CYCLE_WINDOW_OVERLAP");
                    }
                }
            }
            long now = now();
            try (PreparedStatement statement = connection.prepareStatement(
                    """
                    INSERT INTO challenge_cycles(
                        cycle_id, reset_epoch, starts_at_ms, ends_at_ms,
                        policy_sha256, snapshot_canonical, snapshot_sha256, created_at_ms
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    """)) {
                statement.setString(1, cycle.cycleId());
                statement.setLong(2, cycle.resetEpoch());
                statement.setLong(3, cycle.startInclusive().toEpochMilli());
                statement.setLong(4, cycle.endExclusive().toEpochMilli());
                statement.setBytes(5, cycle.policySha256());
                statement.setBytes(6, canonical);
                statement.setBytes(7, hash);
                statement.setLong(8, now);
                ChallengeSql.requireOne(statement.executeUpdate(), "insert Challenge cycle");
            }
            try (PreparedStatement definitionStatement = connection.prepareStatement(
                    """
                    INSERT INTO challenge_cycle_definitions(
                        cycle_id, definition_id, target_cents, base_xp,
                        definition_sha256
                    ) VALUES (?, ?, ?, ?, ?)
                    """);
                 PreparedStatement materialStatement = connection.prepareStatement(
                         """
                         INSERT INTO challenge_definition_materials(
                             cycle_id, definition_id, material_key, material_ordinal
                         ) VALUES (?, ?, ?, ?)
                         """)) {
                for (ChallengeSellDefinition definition : cycle.definitions()) {
                    definitionStatement.setString(1, cycle.cycleId());
                    definitionStatement.setString(2, definition.definitionId());
                    definitionStatement.setLong(3, definition.targetCents());
                    definitionStatement.setLong(4, definition.baseXp());
                    definitionStatement.setBytes(5, definition.definitionSha256());
                    ChallengeSql.requireOne(
                            definitionStatement.executeUpdate(),
                            "insert Challenge definition");
                    for (int ordinal = 0;
                         ordinal < definition.materialKeys().size();
                         ordinal++) {
                        materialStatement.setString(1, cycle.cycleId());
                        materialStatement.setString(2, definition.definitionId());
                        materialStatement.setString(
                                3,
                                definition.materialKeys().get(ordinal));
                        materialStatement.setInt(4, ordinal);
                        ChallengeSql.requireOne(
                                materialStatement.executeUpdate(),
                                "insert Challenge definition material");
                    }
                }
            }
        return mutation(ChallengePhase3Status.APPLIED, "");
    }

    ChallengeMutationResult installCycleWithSelection(
            ChallengeCycleSnapshot cycle,
            ChallengeSelectionEvent selection
    ) throws ChallengeStoreException {
        Objects.requireNonNull(cycle, "cycle");
        Objects.requireNonNull(selection, "selection");
        if (!cycle.cycleId().equals(selection.cycleId())) {
            return mutation(
                    ChallengePhase3Status.REJECTED,
                    "SELECTION_CYCLE_MISMATCH");
        }
        byte[] cycleCanonical = codec.cycleCanonical(cycle);
        byte[] cycleHash = codec.sha256(cycleCanonical);
        byte[] selectionCanonical = codec.selectionCanonical(selection);
        byte[] selectionHash = codec.sha256(selectionCanonical);
        return transaction("install Challenge cycle and selection", () -> {
            ChallengeMutationResult cycleResult = installCycleInTransaction(
                    cycle,
                    cycleCanonical,
                    cycleHash);
            if (cycleResult.status() != ChallengePhase3Status.APPLIED
                    && cycleResult.status()
                    != ChallengePhase3Status.ALREADY_APPLIED) {
                return cycleResult;
            }
            faultInjector.at(
                    ChallengeStoreFaultInjector.FaultPoint
                            .AFTER_CYCLE_INSERT_BEFORE_SELECTION);
            ChallengeMutationResult selectionResult =
                    appendSelectionInTransaction(
                            selection,
                            selectionCanonical,
                            selectionHash);
            if (selectionResult.status() != ChallengePhase3Status.APPLIED
                    && selectionResult.status()
                    != ChallengePhase3Status.ALREADY_APPLIED) {
                if (cycleResult.status() == ChallengePhase3Status.APPLIED) {
                    throw new SQLException(
                            "Initial Challenge selection was rejected ["
                                    + selectionResult.failureCode()
                                    + "].");
                }
                return selectionResult;
            }
            return mutation(
                    cycleResult.status() == ChallengePhase3Status.APPLIED
                            || selectionResult.status()
                            == ChallengePhase3Status.APPLIED
                            ? ChallengePhase3Status.APPLIED
                            : ChallengePhase3Status.ALREADY_APPLIED,
                    "");
        });
    }

    Optional<ChallengeCycleSnapshot> cycleAt(Instant timestamp)
            throws ChallengeStoreException {
        Objects.requireNonNull(timestamp, "timestamp");
        if (timestamp.isBefore(Instant.EPOCH)) {
            throw new IllegalArgumentException("Challenge cycle timestamp is invalid.");
        }
        ensureOpen();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT cycle_id, reset_epoch, starts_at_ms, ends_at_ms,
                       policy_sha256, snapshot_canonical, snapshot_sha256
                FROM challenge_cycles
                WHERE starts_at_ms <= ? AND ? < ends_at_ms
                ORDER BY starts_at_ms
                """)) {
            long millis = timestamp.toEpochMilli();
            statement.setLong(1, millis);
            statement.setLong(2, millis);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return Optional.empty();
                }
                StoredCycle stored = storedCycle(result);
                if (result.next()) {
                    throw new SQLException("Challenge cycle windows overlap.");
                }
                return Optional.of(hydrateCycle(stored));
            }
        } catch (SQLException | IllegalArgumentException exception) {
            throw failure(
                    "Could not read effective Challenge cycle.",
                    exception,
                    true,
                    "CYCLE_STATE_CORRUPT");
        }
    }

    Optional<ChallengeCycleSnapshot> cycle(String cycleId)
            throws ChallengeStoreException {
        validateIdentifier(cycleId, "cycle ID");
        ensureOpen();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT cycle_id, reset_epoch, starts_at_ms, ends_at_ms,
                       policy_sha256, snapshot_canonical, snapshot_sha256
                FROM challenge_cycles
                WHERE cycle_id = ?
                """)) {
            statement.setString(1, cycleId);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return Optional.empty();
                }
                StoredCycle stored = storedCycle(result);
                if (result.next()) {
                    throw new SQLException("Challenge cycle ID is ambiguous.");
                }
                return Optional.of(hydrateCycle(stored));
            }
        } catch (SQLException | IllegalArgumentException exception) {
            throw failure(
                    "Could not read Challenge cycle snapshot.",
                    exception,
                    true,
                    "CYCLE_STATE_CORRUPT");
        }
    }

    ChallengeMutationResult appendSelection(ChallengeSelectionEvent selection)
            throws ChallengeStoreException {
        Objects.requireNonNull(selection, "selection");
        byte[] canonical = codec.selectionCanonical(selection);
        byte[] hash = codec.sha256(canonical);
        return transaction(
                "append Challenge selection",
                () -> appendSelectionInTransaction(selection, canonical, hash));
    }

    private ChallengeMutationResult appendSelectionInTransaction(
            ChallengeSelectionEvent selection,
            byte[] canonical,
            byte[] hash
    ) throws SQLException {
            try (PreparedStatement statement = connection.prepareStatement(
                    """
                    SELECT snapshot_canonical, snapshot_sha256
                    FROM challenge_selection_events
                    WHERE event_id = ?
                    """)) {
                statement.setBytes(1, ChallengeSql.uuidBytes(selection.eventId()));
                try (ResultSet result = statement.executeQuery()) {
                    if (result.next()) {
                        boolean exact = Arrays.equals(canonical, result.getBytes(1))
                                && MessageDigest.isEqual(hash, result.getBytes(2));
                        return mutation(
                                exact
                                        ? ChallengePhase3Status.ALREADY_APPLIED
                                        : ChallengePhase3Status.CONFLICT,
                                exact ? "" : "SELECTION_EVENT_ID_CONFLICT");
                    }
                }
            }
            if (!cycleContains(selection.cycleId(), selection.effectiveAt().toEpochMilli())) {
                return mutation(
                        ChallengePhase3Status.REJECTED,
                        "SELECTION_OUTSIDE_CYCLE");
            }
            try (PreparedStatement statement = connection.prepareStatement(
                    """
                    SELECT COUNT(*)
                    FROM challenge_sell_decisions
                    WHERE cycle_id = ? AND completed_at_ms >= ?
                    """)) {
                statement.setString(1, selection.cycleId());
                statement.setLong(2, selection.effectiveAt().toEpochMilli());
                try (ResultSet result = statement.executeQuery()) {
                    if (!result.next() || result.getLong(1) != 0L) {
                        return mutation(
                                ChallengePhase3Status.REJECTED,
                                "RETROACTIVE_SELECTION");
                    }
                }
            }
            for (String definitionId : selection.activeDefinitionIds()) {
                if (!definitionExists(selection.cycleId(), definitionId)) {
                    return mutation(
                            ChallengePhase3Status.REJECTED,
                            "UNKNOWN_SELECTION_DEFINITION");
                }
            }
            long now = now();
            try (PreparedStatement statement = connection.prepareStatement(
                    """
                    INSERT INTO challenge_selection_events(
                        event_id, cycle_id, effective_at_ms, selection_sha256,
                        snapshot_canonical, snapshot_sha256, created_at_ms
                    ) VALUES (?, ?, ?, ?, ?, ?, ?)
                    """)) {
                statement.setBytes(1, ChallengeSql.uuidBytes(selection.eventId()));
                statement.setString(2, selection.cycleId());
                statement.setLong(3, selection.effectiveAt().toEpochMilli());
                statement.setBytes(4, selection.selectionSha256());
                statement.setBytes(5, canonical);
                statement.setBytes(6, hash);
                statement.setLong(7, now);
                ChallengeSql.requireOne(
                        statement.executeUpdate(),
                        "insert Challenge selection event");
            }
            try (PreparedStatement statement = connection.prepareStatement(
                    """
                    INSERT INTO challenge_selection_definitions(
                        event_id, cycle_id, definition_id
                    ) VALUES (?, ?, ?)
                    """)) {
                for (String definitionId : selection.activeDefinitionIds()) {
                    statement.setBytes(1, ChallengeSql.uuidBytes(selection.eventId()));
                    statement.setString(2, selection.cycleId());
                    statement.setString(3, definitionId);
                    ChallengeSql.requireOne(
                            statement.executeUpdate(),
                            "insert active Challenge selection definition");
                }
            }
            return mutation(ChallengePhase3Status.APPLIED, "");
    }

    Optional<ChallengeSelectionEvent> effectiveSelection(
            String cycleId,
            Instant timestamp
    ) throws ChallengeStoreException {
        validateIdentifier(cycleId, "cycle ID");
        Objects.requireNonNull(timestamp, "timestamp");
        if (timestamp.isBefore(Instant.EPOCH)) {
            throw new IllegalArgumentException("Challenge selection timestamp is invalid.");
        }
        ensureOpen();
        try {
            StoredSelection selection = storedEffectiveSelection(
                    cycleId,
                    timestamp.toEpochMilli());
            return selection == null
                    ? Optional.empty()
                    : Optional.of(hydrateSelection(selection));
        } catch (SQLException | IllegalArgumentException exception) {
            throw failure(
                    "Could not read effective Challenge selection.",
                    exception,
                    true,
                    "SELECTION_STATE_CORRUPT");
        }
    }

    ChallengeMutationResult setPin(
            UUID playerId,
            String cycleId,
            Optional<String> definitionId
    ) throws ChallengeStoreException {
        Objects.requireNonNull(playerId, "playerId");
        validateIdentifier(cycleId, "cycle ID");
        Optional<String> safeDefinition = definitionId == null
                ? Optional.empty()
                : definitionId;
        safeDefinition.ifPresent(value -> validateIdentifier(value, "definition ID"));
        return transaction("set Challenge pin", () -> {
            if (safeDefinition.isPresent()
                    && !definitionExists(cycleId, safeDefinition.orElseThrow())) {
                return mutation(ChallengePhase3Status.NOT_FOUND, "DEFINITION_NOT_FOUND");
            }
            long now = now();
            try (PreparedStatement statement = connection.prepareStatement(
                    """
                    UPDATE challenge_progress
                    SET pinned = 0, revision = revision + 1, updated_at_ms = ?
                    WHERE player_uuid = ? AND cycle_id = ? AND pinned = 1
                    """)) {
                statement.setLong(1, now);
                statement.setBytes(2, ChallengeSql.uuidBytes(playerId));
                statement.setString(3, cycleId);
                statement.executeUpdate();
            }
            if (safeDefinition.isPresent()) {
                try (PreparedStatement statement = connection.prepareStatement(
                        """
                        INSERT INTO challenge_progress(
                            player_uuid, cycle_id, definition_id, earned_cents,
                            claimed_runs, pinned, revision, created_at_ms, updated_at_ms
                        ) VALUES (?, ?, ?, 0, 0, 1, 0, ?, ?)
                        ON CONFLICT(player_uuid, cycle_id, definition_id)
                        DO UPDATE SET pinned = 1, revision = revision + 1,
                                      updated_at_ms = excluded.updated_at_ms
                        """)) {
                    statement.setBytes(1, ChallengeSql.uuidBytes(playerId));
                    statement.setString(2, cycleId);
                    statement.setString(3, safeDefinition.orElseThrow());
                    statement.setLong(4, now);
                    statement.setLong(5, now);
                    ChallengeSql.requireOne(statement.executeUpdate(), "set Challenge pin");
                }
            }
            return mutation(ChallengePhase3Status.APPLIED, "");
        });
    }

    ChallengeMutationResult preparePlayerReset(
            UUID resetId,
            UUID playerId,
            CompletedSellStreamHead sourceHead
    ) throws ChallengeStoreException {
        Objects.requireNonNull(resetId, "resetId");
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(sourceHead, "sourceHead");
        return transaction("prepare Challenge player reset", () -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    """
                    SELECT player_uuid, source_database_id, outbox_cutoff, state
                    FROM challenge_player_reset_intents
                    WHERE reset_id = ?
                    """)) {
                statement.setBytes(1, ChallengeSql.uuidBytes(resetId));
                try (ResultSet result = statement.executeQuery()) {
                    if (result.next()) {
                        boolean exact = playerId.equals(
                                ChallengeSql.uuid(result.getBytes("player_uuid")))
                                && sourceHead.sourceDatabaseId().equals(
                                result.getString("source_database_id"))
                                && sourceHead.highWatermark()
                                == result.getLong("outbox_cutoff");
                        if (result.next()) {
                            throw new SQLException(
                                    "Challenge player reset identity is ambiguous.");
                        }
                        return mutation(
                                exact
                                        ? ChallengePhase3Status.ALREADY_APPLIED
                                        : ChallengePhase3Status.CONFLICT,
                                exact ? "" : "RESET_ID_CONFLICT");
                    }
                }
            }
            StoredStreamState stream = storedStreamState();
            if (stream == null || !"READY".equals(stream.state())) {
                return mutation(
                        ChallengePhase3Status.STREAM_FAILED,
                        stream == null
                                ? "SOURCE_NOT_BOUND"
                                : "STREAM_" + stream.failureCode());
            }
            if (!stream.sourceDatabaseId().equals(
                    sourceHead.sourceDatabaseId())) {
                failStream("RESET_SOURCE_DATABASE_IDENTITY_CONFLICT", now());
                return mutation(
                        ChallengePhase3Status.STREAM_FAILED,
                        "RESET_SOURCE_DATABASE_IDENTITY_CONFLICT");
            }
            if (sourceHead.highWatermark() < stream.activationCutoff()) {
                return mutation(
                        ChallengePhase3Status.CONFLICT,
                        "RESET_CUTOFF_BEFORE_ACTIVATION");
            }
            /*
             * The reset's cutoff is the Money head this reset read itself and
             * is stored only on its own intent row. It deliberately does not
             * touch the shared consumer watermark: the consumer may hold an
             * older, still valid head for a page it is part-way through, and
             * raising the watermark under it used to fail the whole sell
             * stream durably (SOURCE_HIGH_WATERMARK_REGRESSION).
             */
            if (inFlightClaim(playerId) != null) {
                return mutation(
                        ChallengePhase3Status.IN_FLIGHT,
                        "PLAYER_CLAIM_IN_FLIGHT");
            }
            if (hasPreparedPlayerReset(playerId)) {
                return mutation(
                        ChallengePhase3Status.IN_FLIGHT,
                        "PLAYER_RESET_IN_FLIGHT");
            }
            try (PreparedStatement statement = connection.prepareStatement(
                    """
                    SELECT MAX(outbox_cutoff) AS latest_cutoff
                    FROM challenge_player_reset_intents
                    WHERE player_uuid = ? AND source_database_id = ?
                    """)) {
                statement.setBytes(1, ChallengeSql.uuidBytes(playerId));
                statement.setString(2, sourceHead.sourceDatabaseId());
                try (ResultSet result = statement.executeQuery()) {
                    if (!result.next()) {
                        throw new SQLException(
                                "Challenge player reset cutoff query returned no result.");
                    }
                    long previousCutoff = result.getLong("latest_cutoff");
                    if (!result.wasNull()
                            && sourceHead.highWatermark() < previousCutoff) {
                        return mutation(
                                ChallengePhase3Status.CONFLICT,
                                "RESET_CUTOFF_REGRESSION");
                    }
                    if (result.next()) {
                        throw new SQLException(
                                "Challenge player reset cutoff query was ambiguous.");
                    }
                }
            }
            try (PreparedStatement statement = connection.prepareStatement(
                    """
                    INSERT INTO challenge_player_reset_intents(
                        reset_id, player_uuid, source_database_id,
                        outbox_cutoff, state, created_at_ms,
                        completion_cursor, completed_at_ms
                    ) VALUES (?, ?, ?, ?, 'PREPARED', ?, NULL, NULL)
                    """)) {
                statement.setBytes(1, ChallengeSql.uuidBytes(resetId));
                statement.setBytes(2, ChallengeSql.uuidBytes(playerId));
                statement.setString(3, sourceHead.sourceDatabaseId());
                statement.setLong(4, sourceHead.highWatermark());
                statement.setLong(5, now());
                ChallengeSql.requireOne(
                        statement.executeUpdate(),
                        "prepare Challenge player reset intent");
            }
            return mutation(ChallengePhase3Status.APPLIED, "");
        });
    }

    ChallengeMutationResult completePlayerReset(
            UUID resetId,
            UUID playerId
    ) throws ChallengeStoreException {
        Objects.requireNonNull(resetId, "resetId");
        Objects.requireNonNull(playerId, "playerId");
        return transaction("complete Challenge player reset", () -> {
            String state;
            String sourceDatabaseId;
            long outboxCutoff;
            try (PreparedStatement statement = connection.prepareStatement(
                    """
                    SELECT player_uuid, source_database_id, outbox_cutoff, state
                    FROM challenge_player_reset_intents
                    WHERE reset_id = ?
                    """)) {
                statement.setBytes(1, ChallengeSql.uuidBytes(resetId));
                try (ResultSet result = statement.executeQuery()) {
                    if (!result.next()) {
                        return mutation(
                                ChallengePhase3Status.NOT_FOUND,
                                "RESET_INTENT_NOT_FOUND");
                    }
                    if (!playerId.equals(
                            ChallengeSql.uuid(result.getBytes("player_uuid")))) {
                        return mutation(
                                ChallengePhase3Status.CONFLICT,
                                "RESET_ID_CONFLICT");
                    }
                    sourceDatabaseId = result.getString("source_database_id");
                    outboxCutoff = result.getLong("outbox_cutoff");
                    state = result.getString("state");
                    if (result.next()) {
                        throw new SQLException(
                                "Challenge player reset identity is ambiguous.");
                    }
                }
            }
            if ("COMPLETED".equals(state)) {
                return mutation(ChallengePhase3Status.ALREADY_APPLIED, "");
            }
            if (!"PREPARED".equals(state)) {
                throw new SQLException(
                        "Challenge player reset state is invalid.");
            }
            if (inFlightClaim(playerId) != null) {
                return mutation(
                        ChallengePhase3Status.IN_FLIGHT,
                        "PLAYER_CLAIM_IN_FLIGHT");
            }
            StoredStreamState stream = storedStreamState();
            if (stream == null
                    || !"READY".equals(stream.state())
                    || !sourceDatabaseId.equals(stream.sourceDatabaseId())) {
                return mutation(
                        ChallengePhase3Status.STREAM_FAILED,
                        "RESET_SOURCE_STATE_UNAVAILABLE");
            }
            long completionCursor = stream.cursor();
            ChallengeMutationResult reset = resetPlayerInTransaction(
                    resetId,
                    playerId,
                    sourceDatabaseId,
                    outboxCutoff,
                    completionCursor);
            if (reset.status() != ChallengePhase3Status.APPLIED) {
                return reset;
            }
            try (PreparedStatement statement = connection.prepareStatement(
                    """
                    UPDATE challenge_player_reset_intents
                    SET state = 'COMPLETED', completion_cursor = ?,
                        completed_at_ms = ?
                    WHERE reset_id = ? AND player_uuid = ?
                      AND state = 'PREPARED'
                      AND completion_cursor IS NULL
                      AND completed_at_ms IS NULL
                    """)) {
                statement.setLong(1, completionCursor);
                statement.setLong(2, now());
                statement.setBytes(3, ChallengeSql.uuidBytes(resetId));
                statement.setBytes(4, ChallengeSql.uuidBytes(playerId));
                ChallengeSql.requireOne(
                        statement.executeUpdate(),
                        "complete Challenge player reset intent");
            }
            return mutation(ChallengePhase3Status.APPLIED, "");
        });
    }

    private ChallengeMutationResult resetPlayerInTransaction(
            UUID resetId,
            UUID playerId,
            String sourceDatabaseId,
            long outboxCutoff,
            long completionCursor
    )
            throws SQLException {
            long now = now();
            List<ResetPlan> plans = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(
                    """
                    SELECT progress.cycle_id, progress.definition_id,
                           progress.earned_cents, progress.claimed_runs,
                           definition.target_cents
                    FROM challenge_progress progress
                    JOIN challenge_cycle_definitions definition
                      ON definition.cycle_id = progress.cycle_id
                     AND definition.definition_id = progress.definition_id
                    WHERE progress.player_uuid = ?
                    ORDER BY progress.cycle_id, progress.definition_id
                    """)) {
                statement.setBytes(1, ChallengeSql.uuidBytes(playerId));
                try (ResultSet result = statement.executeQuery()) {
                    while (result.next()) {
                        long earnedBefore = result.getLong("earned_cents");
                        long claimedRuns = result.getLong("claimed_runs");
                        long target = result.getLong("target_cents");
                        long preserved = preservedPostCutoffCredits(
                                playerId,
                                result.getString("cycle_id"),
                                result.getString("definition_id"),
                                sourceDatabaseId,
                                outboxCutoff,
                                completionCursor);
                        long earnedAfter = Math.addExact(
                                Math.multiplyExact(claimedRuns, target),
                                preserved);
                        if (earnedAfter > earnedBefore) {
                            throw new SQLException(
                                    "Challenge reset would create negative outstanding progress.");
                        }
                        plans.add(new ResetPlan(
                                result.getString("cycle_id"),
                                result.getString("definition_id"),
                                earnedBefore,
                                claimedRuns,
                                target,
                                earnedAfter,
                                preserved,
                                Math.subtractExact(
                                        earnedBefore,
                                        earnedAfter)));
                    }
                }
            }
            long discarded = 0L;
            for (ResetPlan plan : plans) {
                try {
                    discarded = Math.addExact(
                            discarded,
                            plan.discardedCents());
                } catch (ArithmeticException overflow) {
                    return mutation(
                            ChallengePhase3Status.REJECTED,
                            "RESET_DISCARD_TOTAL_RANGE_EXHAUSTED");
                }
            }
            final long resetSequence;
            try (PreparedStatement statement = connection.prepareStatement(
                    """
                    INSERT INTO challenge_player_resets(
                        reset_id, player_uuid, affected_progress_rows,
                        discarded_cents, reset_at_ms
                    ) VALUES (?, ?, ?, ?, ?)
                    RETURNING reset_sequence
                    """)) {
                statement.setBytes(1, ChallengeSql.uuidBytes(resetId));
                statement.setBytes(2, ChallengeSql.uuidBytes(playerId));
                statement.setInt(3, plans.size());
                statement.setLong(4, discarded);
                statement.setLong(5, now);
                try (ResultSet result = statement.executeQuery()) {
                    if (!result.next()) {
                        throw new SQLException(
                                "Challenge player reset audit returned no identity.");
                    }
                    resetSequence = result.getLong(1);
                    if (resetSequence <= 0L || result.next()) {
                        throw new SQLException(
                                "Challenge player reset audit identity is ambiguous.");
                    }
                }
            }
            try (PreparedStatement audit = connection.prepareStatement(
                    """
                    INSERT INTO challenge_player_reset_rows(
                        reset_sequence, player_uuid, cycle_id, definition_id,
                        earned_before_cents, claimed_runs_at_reset,
                        target_cents, earned_after_cents,
                        preserved_post_cutoff_cents, discarded_cents
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """);
                 PreparedStatement update = connection.prepareStatement(
                         """
                         UPDATE challenge_progress
                         SET earned_cents = ?, pinned = 0,
                             revision = revision + 1, updated_at_ms = ?
                         WHERE player_uuid = ? AND cycle_id = ?
                           AND definition_id = ? AND earned_cents = ?
                           AND claimed_runs = ?
                         """)) {
                for (ResetPlan plan : plans) {
                    audit.setLong(1, resetSequence);
                    audit.setBytes(2, ChallengeSql.uuidBytes(playerId));
                    audit.setString(3, plan.cycleId());
                    audit.setString(4, plan.definitionId());
                    audit.setLong(5, plan.earnedBeforeCents());
                    audit.setLong(6, plan.claimedRuns());
                    audit.setLong(7, plan.targetCents());
                    audit.setLong(8, plan.earnedAfterCents());
                    audit.setLong(9, plan.preservedPostCutoffCents());
                    audit.setLong(10, plan.discardedCents());
                    ChallengeSql.requireOne(
                            audit.executeUpdate(),
                            "append Challenge reset row audit");

                    update.setLong(1, plan.earnedAfterCents());
                    update.setLong(2, now);
                    update.setBytes(3, ChallengeSql.uuidBytes(playerId));
                    update.setString(4, plan.cycleId());
                    update.setString(5, plan.definitionId());
                    update.setLong(6, plan.earnedBeforeCents());
                    update.setLong(7, plan.claimedRuns());
                    ChallengeSql.requireOne(
                            update.executeUpdate(),
                            "apply audited Challenge progress reset");
                }
            }
            return mutation(ChallengePhase3Status.APPLIED, "");
    }

    private long preservedPostCutoffCredits(
            UUID playerId,
            String cycleId,
            String definitionId,
            String sourceDatabaseId,
            long outboxCutoff,
            long completionCursor
    ) throws SQLException {
        long total = 0L;
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT credit.credited_cents
                FROM challenge_sell_decision_credits credit
                JOIN challenge_sell_decisions decision
                  ON decision.outbox_sequence = credit.outbox_sequence
                WHERE decision.player_uuid = ?
                  AND decision.source_database_id = ?
                  AND credit.cycle_id = ?
                  AND credit.definition_id = ?
                  AND credit.outbox_sequence > ?
                  AND credit.outbox_sequence <= ?
                ORDER BY credit.outbox_sequence
                """)) {
            statement.setBytes(1, ChallengeSql.uuidBytes(playerId));
            statement.setString(2, sourceDatabaseId);
            statement.setString(3, cycleId);
            statement.setString(4, definitionId);
            statement.setLong(5, outboxCutoff);
            statement.setLong(6, completionCursor);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    try {
                        total = Math.addExact(
                                total,
                                result.getLong("credited_cents"));
                    } catch (ArithmeticException overflow) {
                        throw new SQLException(
                                "Challenge post-reset preserved earnings overflow.",
                                overflow);
                    }
                }
            }
        }
        return total;
    }

    List<ChallengePlayerResetSnapshot> pendingPlayerResets(int limit)
            throws ChallengeStoreException {
        if (limit < 1 || limit > 1_000) {
            throw new IllegalArgumentException(
                    "Pending player reset limit must be between 1 and 1000.");
        }
        ensureOpen();
        List<ChallengePlayerResetSnapshot> resets = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT reset_id, player_uuid, created_at_ms
                       , source_database_id, outbox_cutoff
                FROM challenge_player_reset_intents
                WHERE state = 'PREPARED'
                ORDER BY created_at_ms, reset_id
                LIMIT ?
                """)) {
            statement.setInt(1, limit);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    resets.add(new ChallengePlayerResetSnapshot(
                            ChallengeSql.uuid(result.getBytes("reset_id")),
                            ChallengeSql.uuid(result.getBytes("player_uuid")),
                            result.getString("source_database_id"),
                            result.getLong("outbox_cutoff"),
                            false,
                            Instant.ofEpochMilli(result.getLong("created_at_ms")),
                            Optional.empty()));
                }
            }
            return List.copyOf(resets);
        } catch (SQLException | IllegalArgumentException exception) {
            throw failure(
                    "Could not read pending Challenge player resets.",
                    exception,
                    true,
                    "PLAYER_RESET_STATE_CORRUPT");
        }
    }

    List<ChallengeProgressSnapshot> progress(UUID playerId, String cycleId)
            throws ChallengeStoreException {
        Objects.requireNonNull(playerId, "playerId");
        validateIdentifier(cycleId, "cycle ID");
        ensureOpen();
        List<ChallengeProgressSnapshot> snapshots = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT definition.definition_id, definition.target_cents,
                       COALESCE(progress.earned_cents, 0) AS earned_cents,
                       COALESCE(progress.claimed_runs, 0) AS claimed_runs,
                       COALESCE(progress.pinned, 0) AS pinned,
                       COALESCE(progress.revision, 0) AS revision
                FROM challenge_cycle_definitions definition
                LEFT JOIN challenge_progress progress
                  ON progress.cycle_id = definition.cycle_id
                 AND progress.definition_id = definition.definition_id
                 AND progress.player_uuid = ?
                WHERE definition.cycle_id = ?
                ORDER BY definition.definition_id
                """)) {
            statement.setBytes(1, ChallengeSql.uuidBytes(playerId));
            statement.setString(2, cycleId);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    long target = result.getLong("target_cents");
                    long earned = result.getLong("earned_cents");
                    long claimed = result.getLong("claimed_runs");
                    ProgressMath math = progressMath(earned, claimed, target);
                    snapshots.add(new ChallengeProgressSnapshot(
                            playerId,
                            cycleId,
                            result.getString("definition_id"),
                            earned,
                            math.presentedProgress(),
                            target,
                            claimed,
                            math.claimableRuns(),
                            result.getInt("pinned") == 1,
                            result.getLong("revision")));
                }
            }
            return List.copyOf(snapshots);
        } catch (SQLException | IllegalArgumentException | ArithmeticException exception) {
            throw failure(
                    "Could not read Challenge progress.",
                    exception,
                    true,
                    "PROGRESS_STATE_CORRUPT");
        }
    }

    List<ChallengeProgressSnapshot> claimableProgress(UUID playerId, int limit)
            throws ChallengeStoreException {
        Objects.requireNonNull(playerId, "playerId");
        if (limit < 1 || limit > 1_000) {
            throw new IllegalArgumentException(
                    "Claimable Challenge progress limit must be between 1 and 1000.");
        }
        ensureOpen();
        List<ChallengeProgressSnapshot> snapshots = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT progress.cycle_id, progress.definition_id,
                       progress.earned_cents, progress.claimed_runs,
                       progress.pinned, progress.revision,
                       definition.target_cents
                FROM challenge_progress progress
                JOIN challenge_cycle_definitions definition
                  ON definition.cycle_id = progress.cycle_id
                 AND definition.definition_id = progress.definition_id
                JOIN challenge_cycles cycle ON cycle.cycle_id = progress.cycle_id
                WHERE progress.player_uuid = ?
                  AND progress.earned_cents
                      - progress.claimed_runs * definition.target_cents
                      >= definition.target_cents
                ORDER BY cycle.starts_at_ms, cycle.reset_epoch,
                         progress.definition_id
                LIMIT ?
                """)) {
            statement.setBytes(1, ChallengeSql.uuidBytes(playerId));
            statement.setInt(2, limit);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    long earned = result.getLong("earned_cents");
                    long claimed = result.getLong("claimed_runs");
                    long target = result.getLong("target_cents");
                    ProgressMath math = progressMath(earned, claimed, target);
                    snapshots.add(new ChallengeProgressSnapshot(
                            playerId,
                            result.getString("cycle_id"),
                            result.getString("definition_id"),
                            earned,
                            math.presentedProgress(),
                            target,
                            claimed,
                            math.claimableRuns(),
                            result.getInt("pinned") == 1,
                            result.getLong("revision")));
                }
            }
            return List.copyOf(snapshots);
        } catch (SQLException | IllegalArgumentException | ArithmeticException exception) {
            throw failure(
                    "Could not read cross-cycle claimable Challenge progress.",
                    exception,
                    true,
                    "PROGRESS_STATE_CORRUPT");
        }
    }

    ChallengeReceiptDecision consume(
            CompletedSellStreamHead sourceHead,
            CompletedSellOutboxEvent event
    ) throws ChallengeStoreException {
        Objects.requireNonNull(sourceHead, "sourceHead");
        Objects.requireNonNull(event, "event");
        byte[] receiptCanonical = codec.receiptCanonical(event.receipt());
        byte[] observationCanonical = codec.observationCanonical(event);
        byte[] observationHash = codec.sha256(observationCanonical);
        String validationFailure = receiptValidationFailure(event, receiptCanonical);

        ConsumeOutcome outcome = transaction("consume completed sell receipt", () -> {
            StoredStreamState stream = storedStreamState();
            if (stream == null) {
                return streamFailure("SOURCE_NOT_BOUND", now());
            }
            if (!"READY".equals(stream.state())) {
                return new ConsumeOutcome(null, "STREAM_" + stream.failureCode());
            }
            if (!stream.sourceDatabaseId().equals(sourceHead.sourceDatabaseId())) {
                return streamFailure("SOURCE_DATABASE_IDENTITY_CONFLICT", now());
            }
            /*
             * Only a head below what was durably consumed is a regression. A
             * head older than the stored watermark is normal: the consumer
             * reuses one head for a whole page, and it still covers every
             * sequence in that page (checked just below).
             */
            if (sourceHead.highWatermark() < stream.cursor()) {
                return streamFailure(WATERMARK_REGRESSION, now());
            }
            if (event.sequence() > sourceHead.highWatermark()) {
                return streamFailure("EVENT_ABOVE_SOURCE_HIGH_WATERMARK", now());
            }
            if (event.sequence() <= stream.cursor()) {
                StoredDecision existing = storedDecision(event.sequence());
                if (existing == null
                        || !MessageDigest.isEqual(
                        observationHash,
                        existing.observationSha256())
                        || !Arrays.equals(
                        observationCanonical,
                        existing.observationCanonical())) {
                    return streamFailure("REPLAY_IDENTITY_CONFLICT", now());
                }
                return new ConsumeOutcome(hydrateDecision(existing, true), "");
            }
            if (event.sequence() != Math.addExact(stream.cursor(), 1L)) {
                return streamFailure("SOURCE_SEQUENCE_GAP", now());
            }
            if (hasDecisionIdentityCollision(event)) {
                return streamFailure("SOURCE_EVENT_IDENTITY_COLLISION", now());
            }

            ChallengeReceiptDisposition disposition;
            String reasonCode;
            String cycleId = null;
            UUID selectionEventId = null;
            List<ChallengeDecisionCredit> credits = List.of();
            if (!validationFailure.isEmpty()) {
                disposition = ChallengeReceiptDisposition.QUARANTINED;
                reasonCode = validationFailure;
            } else if (playerResetCovers(
                    event.receipt().playerId(),
                    stream.sourceDatabaseId(),
                    event.sequence())) {
                disposition = ChallengeReceiptDisposition.NO_OP;
                reasonCode = "PLAYER_RESET_CUTOFF";
            } else {
                List<StoredCycle> cycles = storedCyclesAt(
                        event.receipt().completedAt().toEpochMilli());
                if (cycles.isEmpty()) {
                    disposition = ChallengeReceiptDisposition.NO_OP;
                    reasonCode = "NO_PERSISTED_CYCLE";
                } else if (cycles.size() > 1) {
                    return streamFailure("OVERLAPPING_CYCLE_STATE", now());
                } else {
                    StoredCycle cycle = cycles.getFirst();
                    cycleId = cycle.cycleId();
                    StoredSelection selection = storedEffectiveSelection(
                            cycleId,
                            event.receipt().completedAt().toEpochMilli());
                    if (selection == null) {
                        disposition = ChallengeReceiptDisposition.NO_OP;
                        reasonCode = "NO_EFFECTIVE_SELECTION";
                    } else {
                        selectionEventId = selection.eventId();
                        List<CreditPlan> plans = creditPlans(
                                cycleId,
                                selection.eventId(),
                                event.receipt().lines());
                        if (plans.isEmpty()) {
                            disposition = ChallengeReceiptDisposition.NO_OP;
                            reasonCode = "NO_MATCHING_SELL_LINES";
                        } else {
                            List<ChallengeDecisionCredit> mutableCredits =
                                    new ArrayList<>(plans.size());
                            boolean progressRangeExhausted = false;
                            for (CreditPlan plan : plans) {
                                StoredProgress progress = storedProgress(
                                        event.receipt().playerId(),
                                        cycleId,
                                        plan.definitionId());
                                long earnedBefore = progress == null
                                        ? 0L
                                        : progress.earnedCents();
                                final long earnedAfter;
                                try {
                                    earnedAfter = Math.addExact(
                                            earnedBefore,
                                            plan.creditCents());
                                } catch (ArithmeticException overflow) {
                                    progressRangeExhausted = true;
                                    break;
                                }
                                mutableCredits.add(new ChallengeDecisionCredit(
                                        plan.definitionId(),
                                        plan.creditCents(),
                                        earnedBefore,
                                        earnedAfter));
                            }
                            if (progressRangeExhausted) {
                                credits = List.of();
                                disposition =
                                        ChallengeReceiptDisposition.QUARANTINED;
                                reasonCode =
                                        "CUMULATIVE_EARNINGS_RANGE_EXHAUSTED";
                            } else {
                                credits = List.copyOf(mutableCredits);
                                disposition =
                                        ChallengeReceiptDisposition.APPLIED;
                                reasonCode = "";
                            }
                        }
                    }
                }
            }

            byte[] decisionCanonical = codec.decisionCanonical(
                    event,
                    observationHash,
                    disposition,
                    reasonCode,
                    cycleId,
                    selectionEventId,
                    credits);
            byte[] decisionHash = codec.sha256(decisionCanonical);
            long decidedAt = now();
            faultInjector.at(ChallengeStoreFaultInjector.FaultPoint.BEFORE_RECEIPT_DECISION);
            insertDecision(
                    sourceHead.sourceDatabaseId(),
                    event,
                    observationCanonical,
                    observationHash,
                    disposition,
                    reasonCode,
                    cycleId,
                    selectionEventId,
                    decisionCanonical,
                    decisionHash,
                    decidedAt);
            insertDecisionLines(event);
            if (disposition == ChallengeReceiptDisposition.APPLIED) {
                applyCredits(
                        event.receipt().playerId(),
                        Objects.requireNonNull(cycleId),
                        event.sequence(),
                        credits,
                        decidedAt);
            }
            faultInjector.at(ChallengeStoreFaultInjector.FaultPoint.AFTER_PROGRESS_UPDATE);
            faultInjector.at(ChallengeStoreFaultInjector.FaultPoint.BEFORE_CURSOR_ADVANCE);
            try (PreparedStatement statement = connection.prepareStatement(
                    """
                    UPDATE challenge_sell_stream_state
                    SET cursor_sequence = ?,
                        source_high_watermark = MAX(source_high_watermark, ?),
                        revision = revision + 1, updated_at_ms = ?
                    WHERE singleton = 1 AND state = 'READY' AND cursor_sequence = ?
                    """)) {
                statement.setLong(1, event.sequence());
                statement.setLong(2, sourceHead.highWatermark());
                statement.setLong(3, decidedAt);
                statement.setLong(4, stream.cursor());
                ChallengeSql.requireOne(
                        statement.executeUpdate(),
                        "advance Challenge source cursor");
            }
            return new ConsumeOutcome(
                    new ChallengeReceiptDecision(
                            event.sequence(),
                            event.eventId(),
                            event.receipt().saleId(),
                            disposition,
                            Optional.ofNullable(cycleId),
                            credits,
                            reasonCode,
                            Instant.ofEpochMilli(decidedAt),
                            false),
                    "");
        });
        if (!outcome.failureCode().isEmpty()) {
            throw failure(
                    "Challenge sell stream failed closed [" + outcome.failureCode() + "].",
                    null,
                    true,
                    outcome.failureCode());
        }
        return Objects.requireNonNull(outcome.decision());
    }

    private boolean hasPreparedPlayerReset(UUID playerId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT 1
                FROM challenge_player_reset_intents
                WHERE player_uuid = ? AND state = 'PREPARED'
                LIMIT 1
                """)) {
            statement.setBytes(1, ChallengeSql.uuidBytes(playerId));
            try (ResultSet result = statement.executeQuery()) {
                return result.next();
            }
        }
    }

    private boolean playerResetCovers(
            UUID playerId,
            String sourceDatabaseId,
            long outboxSequence
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT 1
                FROM challenge_player_reset_intents
                WHERE player_uuid = ?
                  AND source_database_id = ?
                  AND outbox_cutoff >= ?
                LIMIT 1
                """)) {
            statement.setBytes(1, ChallengeSql.uuidBytes(playerId));
            statement.setString(2, sourceDatabaseId);
            statement.setLong(3, outboxSequence);
            try (ResultSet result = statement.executeQuery()) {
                return result.next();
            }
        }
    }

    Optional<ChallengeReceiptDecision> decision(long outboxSequence)
            throws ChallengeStoreException {
        if (outboxSequence <= 0L) {
            throw new IllegalArgumentException(
                    "Challenge decision sequence must be positive.");
        }
        ensureOpen();
        try {
            StoredDecision decision = storedDecision(outboxSequence);
            return decision == null
                    ? Optional.empty()
                    : Optional.of(hydrateDecision(decision, false));
        } catch (SQLException | IllegalArgumentException exception) {
            throw failure(
                    "Could not read Challenge receipt decision.",
                    exception,
                    true,
                    "DECISION_STATE_CORRUPT");
        }
    }

    private String receiptValidationFailure(
            CompletedSellOutboxEvent event,
            byte[] receiptCanonical
    ) {
        CompletedSellReceipt receipt = event.receipt();
        if (event.sequence() <= 0L
                || receipt.sequence() <= 0L
                || event.eventId() == null
                || receipt.saleId() == null
                || receipt.receiptId() == null
                || receipt.moneyOperationId() == null
                || receipt.playerId() == null) {
            return "INVALID_SOURCE_IDENTITY";
        }
        if (!receipt.saleId().equals(receipt.moneyOperationId())) {
            return "MONEY_OPERATION_ID_MISMATCH";
        }
        if (receipt.total() == null || !receipt.total().isPositive()) {
            return "INVALID_RECEIPT_TOTAL";
        }
        byte[] manifest = receipt.itemManifestSha256();
        if (manifest.length != 32) {
            return "INVALID_ITEM_MANIFEST_HASH";
        }
        if (!receipt.priceCatalogFingerprint().matches("[0-9a-f]{64}")) {
            return "INVALID_PRICE_CATALOGUE_HASH";
        }
        if (receipt.completedAt().isBefore(Instant.EPOCH)) {
            return "INVALID_COMPLETION_TIMESTAMP";
        }
        long subtotal = 0L;
        String previous = null;
        for (CompletedSellReceipt.Line line : receipt.lines()) {
            if (line.materialKey() == null
                    || !line.materialKey().matches("[a-z0-9_.-]+:[a-z0-9_./-]+")
                    || line.quantity() <= 0L
                    || line.subtotal() == null
                    || !line.subtotal().isPositive()
                    || (previous != null
                    && previous.compareTo(line.materialKey()) >= 0)) {
                return "INVALID_RECEIPT_LINES";
            }
            previous = line.materialKey();
            try {
                subtotal = Math.addExact(subtotal, line.subtotal().cents());
            } catch (ArithmeticException overflow) {
                return "RECEIPT_LINE_TOTAL_OVERFLOW";
            }
        }
        if (subtotal != receipt.total().cents()) {
            return "RECEIPT_LINE_TOTAL_MISMATCH";
        }
        if (!MessageDigest.isEqual(
                receipt.receiptSha256(),
                codec.sha256(receiptCanonical))) {
            return "RECEIPT_SHA256_MISMATCH";
        }
        return "";
    }

    private void insertDecision(
            String sourceDatabaseId,
            CompletedSellOutboxEvent event,
            byte[] observationCanonical,
            byte[] observationHash,
            ChallengeReceiptDisposition disposition,
            String reasonCode,
            String cycleId,
            UUID selectionEventId,
            byte[] decisionCanonical,
            byte[] decisionHash,
            long decidedAt
    ) throws SQLException {
        CompletedSellReceipt receipt = event.receipt();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                INSERT INTO challenge_sell_decisions(
                    outbox_sequence, source_database_id, event_id, receipt_sequence,
                    sale_id, receipt_id, money_operation_id, player_uuid, total_cents,
                    item_manifest_sha256, price_catalog_sha256, completed_at_ms,
                    receipt_sha256, observation_canonical, observation_sha256,
                    disposition, reason_code, cycle_id, selection_event_id,
                    decision_canonical, decision_sha256, decided_at_ms
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            statement.setLong(1, event.sequence());
            statement.setString(2, sourceDatabaseId);
            statement.setBytes(3, ChallengeSql.uuidBytes(event.eventId()));
            statement.setLong(4, receipt.sequence());
            statement.setBytes(5, ChallengeSql.uuidBytes(receipt.saleId()));
            statement.setBytes(6, ChallengeSql.uuidBytes(receipt.receiptId()));
            statement.setBytes(7, ChallengeSql.uuidBytes(receipt.moneyOperationId()));
            statement.setBytes(8, ChallengeSql.uuidBytes(receipt.playerId()));
            statement.setLong(9, receipt.total().cents());
            statement.setBytes(10, receipt.itemManifestSha256());
            statement.setString(11, receipt.priceCatalogFingerprint());
            statement.setLong(12, receipt.completedAt().toEpochMilli());
            statement.setBytes(13, receipt.receiptSha256());
            statement.setBytes(14, observationCanonical);
            statement.setBytes(15, observationHash);
            statement.setString(16, disposition.name());
            statement.setString(17, reasonCode);
            if (cycleId == null) {
                statement.setNull(18, Types.VARCHAR);
            } else {
                statement.setString(18, cycleId);
            }
            if (selectionEventId == null) {
                statement.setNull(19, Types.BLOB);
            } else {
                statement.setBytes(19, ChallengeSql.uuidBytes(selectionEventId));
            }
            statement.setBytes(20, decisionCanonical);
            statement.setBytes(21, decisionHash);
            statement.setLong(22, decidedAt);
            ChallengeSql.requireOne(
                    statement.executeUpdate(),
                    "insert Challenge receipt decision");
        }
    }

    private void insertDecisionLines(CompletedSellOutboxEvent event) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                INSERT INTO challenge_sell_decision_lines(
                    outbox_sequence, line_ordinal, material_key, quantity, subtotal_cents
                ) VALUES (?, ?, ?, ?, ?)
                """)) {
            List<CompletedSellReceipt.Line> lines = event.receipt().lines();
            for (int ordinal = 0; ordinal < lines.size(); ordinal++) {
                CompletedSellReceipt.Line line = lines.get(ordinal);
                statement.setLong(1, event.sequence());
                statement.setInt(2, ordinal);
                statement.setString(3, line.materialKey());
                statement.setLong(4, line.quantity());
                statement.setLong(5, line.subtotal().cents());
                ChallengeSql.requireOne(
                        statement.executeUpdate(),
                        "insert Challenge receipt line");
            }
        }
    }

    private void applyCredits(
            UUID playerId,
            String cycleId,
            long outboxSequence,
            List<ChallengeDecisionCredit> credits,
            long now
    ) throws SQLException {
        try (PreparedStatement progressStatement = connection.prepareStatement(
                """
                INSERT INTO challenge_progress(
                    player_uuid, cycle_id, definition_id, earned_cents,
                    claimed_runs, pinned, revision, created_at_ms, updated_at_ms
                ) VALUES (?, ?, ?, ?, 0, 0, 0, ?, ?)
                ON CONFLICT(player_uuid, cycle_id, definition_id)
                DO UPDATE SET earned_cents = excluded.earned_cents,
                              revision = challenge_progress.revision + 1,
                              updated_at_ms = excluded.updated_at_ms
                WHERE challenge_progress.earned_cents = ?
                """);
             PreparedStatement creditStatement = connection.prepareStatement(
                     """
                     INSERT INTO challenge_sell_decision_credits(
                         outbox_sequence, cycle_id, definition_id, credited_cents,
                         earned_before_cents, earned_after_cents
                     ) VALUES (?, ?, ?, ?, ?, ?)
                     """)) {
            for (ChallengeDecisionCredit credit : credits) {
                progressStatement.setBytes(1, ChallengeSql.uuidBytes(playerId));
                progressStatement.setString(2, cycleId);
                progressStatement.setString(3, credit.definitionId());
                progressStatement.setLong(4, credit.earnedAfterCents());
                progressStatement.setLong(5, now);
                progressStatement.setLong(6, now);
                progressStatement.setLong(7, credit.earnedBeforeCents());
                ChallengeSql.requireOne(
                        progressStatement.executeUpdate(),
                        "update cumulative Challenge earnings");

                creditStatement.setLong(1, outboxSequence);
                creditStatement.setString(2, cycleId);
                creditStatement.setString(3, credit.definitionId());
                creditStatement.setLong(4, credit.creditedCents());
                creditStatement.setLong(5, credit.earnedBeforeCents());
                creditStatement.setLong(6, credit.earnedAfterCents());
                ChallengeSql.requireOne(
                        creditStatement.executeUpdate(),
                        "insert Challenge decision credit");
            }
        }
    }

    ChallengeClaimResult prepareClaim(ChallengeClaimRequest request)
            throws ChallengeStoreException {
        Objects.requireNonNull(request, "request");
        byte[] requestCanonical = codec.claimRequestCanonical(request);
        byte[] requestHash = codec.sha256(requestCanonical);
        return transaction("prepare Challenge XP claim", () -> {
            StoredClaim existing = storedClaim(request.claimId());
            long attemptedAt = now();
            if (existing != null) {
                boolean exact = Arrays.equals(
                        requestCanonical,
                        existing.requestCanonical())
                        && MessageDigest.isEqual(
                        requestHash,
                        existing.requestSha256());
                ChallengePhase3Status status;
                String failureCode;
                if (!exact) {
                    status = ChallengePhase3Status.CONFLICT;
                    failureCode = "CLAIM_ID_CONFLICT";
                } else if ("ACKED".equals(existing.state())) {
                    status = ChallengePhase3Status.ALREADY_ACKED;
                    failureCode = "";
                } else if ("PREPARED".equals(existing.state())) {
                    status = ChallengePhase3Status.ALREADY_PREPARED;
                    failureCode = "";
                } else {
                    status = ChallengePhase3Status.REJECTED;
                    failureCode = "CLAIM_QUARANTINED";
                }
                insertClaimAttempt(
                        request.claimId(),
                        existing.claimId(),
                        request.playerId(),
                        "PREPARE",
                        status.name(),
                        requestHash,
                        attemptedAt);
                return claimResult(
                        status,
                        exact ? Optional.of(hydrateClaim(existing)) : Optional.empty(),
                        failureCode);
            }

            if (hasPreparedPlayerReset(request.playerId())) {
                /*
                 * The plugin's in-memory reset guard is the first line; this is
                 * the durable one. A PREPARED reset is about to discard this
                 * player's unclaimed progress, so no new claim may start from it.
                 */
                insertClaimAttempt(
                        request.claimId(),
                        null,
                        request.playerId(),
                        "PREPARE",
                        "REJECTED",
                        requestHash,
                        attemptedAt);
                return claimResult(
                        ChallengePhase3Status.REJECTED,
                        Optional.empty(),
                        "PLAYER_RESET_IN_FLIGHT");
            }
            StoredDefinition definition = storedDefinition(
                    request.cycleId(),
                    request.definitionId());
            if (definition == null) {
                insertClaimAttempt(
                        request.claimId(),
                        null,
                        request.playerId(),
                        "PREPARE",
                        "NOT_FOUND",
                        requestHash,
                        attemptedAt);
                return claimResult(
                        ChallengePhase3Status.NOT_FOUND,
                        Optional.empty(),
                        "DEFINITION_NOT_FOUND");
            }
            StoredProgress progress = storedProgress(
                    request.playerId(),
                    request.cycleId(),
                    request.definitionId());
            if (progress == null) {
                insertClaimAttempt(
                        request.claimId(),
                        null,
                        request.playerId(),
                        "PREPARE",
                        "NOT_READY",
                        requestHash,
                        attemptedAt);
                return claimResult(
                        ChallengePhase3Status.NOT_READY,
                        Optional.empty(),
                        "CHALLENGE_NOT_READY");
            }
            ProgressMath progressMath = progressMath(
                    progress.earnedCents(),
                    progress.claimedRuns(),
                    definition.targetCents());
            if (progressMath.claimableRuns() < 1L) {
                insertClaimAttempt(
                        request.claimId(),
                        null,
                        request.playerId(),
                        "PREPARE",
                        "NOT_READY",
                        requestHash,
                        attemptedAt);
                return claimResult(
                        ChallengePhase3Status.NOT_READY,
                        Optional.empty(),
                        "CHALLENGE_NOT_READY");
            }
            StoredClaim inFlight = inFlightClaim(request.playerId());
            if (inFlight != null) {
                insertClaimAttempt(
                        request.claimId(),
                        inFlight.claimId(),
                        request.playerId(),
                        "PREPARE",
                        "IN_FLIGHT",
                        requestHash,
                        attemptedAt);
                return claimResult(
                        ChallengePhase3Status.IN_FLIGHT,
                        Optional.of(hydrateClaim(inFlight)),
                        "PLAYER_CLAIM_IN_FLIGHT");
            }

            StoredAwardHead head = storedAwardHead(request.playerId());
            long awardSequence = head == null
                    ? 1L
                    : Math.addExact(head.lastAwardSequence(), 1L);
            byte[] previousChain = head == null
                    ? codec.zeroHash()
                    : head.lastAwardChainSha256();
            long claimedRun = Math.addExact(progress.claimedRuns(), 1L);
            byte[] awardChain = codec.sha256(codec.awardChainCanonical(
                    request,
                    claimedRun,
                    awardSequence,
                    definition.baseXp(),
                    previousChain,
                    requestHash));

            faultInjector.at(ChallengeStoreFaultInjector.FaultPoint.BEFORE_CLAIM_INSERT);
            try (PreparedStatement statement = connection.prepareStatement(
                    """
                    INSERT INTO challenge_xp_claims(
                        claim_id, player_uuid, cycle_id, definition_id, claimed_run,
                        award_sequence, previous_award_chain_sha256,
                        award_chain_sha256, base_xp, adjusted_xp,
                        adjustment_sha256, request_canonical, request_sha256,
                        state, failure_code, revision, prepared_at_ms, updated_at_ms
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?,
                              'PREPARED', '', 0, ?, ?)
                    """)) {
                statement.setBytes(1, ChallengeSql.uuidBytes(request.claimId()));
                statement.setBytes(2, ChallengeSql.uuidBytes(request.playerId()));
                statement.setString(3, request.cycleId());
                statement.setString(4, request.definitionId());
                statement.setLong(5, claimedRun);
                statement.setLong(6, awardSequence);
                statement.setBytes(7, previousChain);
                statement.setBytes(8, awardChain);
                statement.setLong(9, definition.baseXp());
                statement.setLong(10, request.adjustedXp());
                statement.setBytes(11, request.adjustmentSha256());
                statement.setBytes(12, requestCanonical);
                statement.setBytes(13, requestHash);
                statement.setLong(14, attemptedAt);
                statement.setLong(15, attemptedAt);
                ChallengeSql.requireOne(
                        statement.executeUpdate(),
                        "insert prepared Challenge XP claim");
            }
            if (head == null) {
                try (PreparedStatement statement = connection.prepareStatement(
                        """
                        INSERT INTO challenge_xp_award_heads(
                            player_uuid, last_award_sequence,
                            last_award_chain_sha256, revision, updated_at_ms
                        ) VALUES (?, ?, ?, 1, ?)
                        """)) {
                    statement.setBytes(1, ChallengeSql.uuidBytes(request.playerId()));
                    statement.setLong(2, awardSequence);
                    statement.setBytes(3, awardChain);
                    statement.setLong(4, attemptedAt);
                    ChallengeSql.requireOne(
                            statement.executeUpdate(),
                            "insert Challenge XP award head");
                }
            } else {
                try (PreparedStatement statement = connection.prepareStatement(
                        """
                        UPDATE challenge_xp_award_heads
                        SET last_award_sequence = ?, last_award_chain_sha256 = ?,
                            revision = revision + 1, updated_at_ms = ?
                        WHERE player_uuid = ? AND last_award_sequence = ?
                          AND last_award_chain_sha256 = ?
                        """)) {
                    statement.setLong(1, awardSequence);
                    statement.setBytes(2, awardChain);
                    statement.setLong(3, attemptedAt);
                    statement.setBytes(4, ChallengeSql.uuidBytes(request.playerId()));
                    statement.setLong(5, head.lastAwardSequence());
                    statement.setBytes(6, head.lastAwardChainSha256());
                    ChallengeSql.requireOne(
                            statement.executeUpdate(),
                            "advance Challenge XP award head");
                }
            }
            faultInjector.at(ChallengeStoreFaultInjector.FaultPoint.AFTER_CLAIM_INSERT);
            insertClaimAttempt(
                    request.claimId(),
                    request.claimId(),
                    request.playerId(),
                    "PREPARE",
                    "PREPARED",
                    requestHash,
                    attemptedAt);
            return claimResult(
                    ChallengePhase3Status.PREPARED,
                    Optional.of(hydrateClaim(
                            Objects.requireNonNull(storedClaim(request.claimId())))),
                    "");
        });
    }

    ChallengeClaimResult acknowledgeClaim(ChallengeClaimAcknowledgement acknowledgement)
            throws ChallengeStoreException {
        Objects.requireNonNull(acknowledgement, "acknowledgement");
        byte[] acknowledgementCanonical =
                codec.claimAcknowledgementCanonical(acknowledgement);
        byte[] acknowledgementHash = codec.sha256(acknowledgementCanonical);
        return transaction("acknowledge Challenge XP claim", () -> {
            StoredClaim claim = storedClaim(acknowledgement.claimId());
            long attemptedAt = now();
            if (claim == null) {
                insertClaimAttempt(
                        acknowledgement.claimId(),
                        null,
                        null,
                        "ACK",
                        "NOT_FOUND",
                        acknowledgementHash,
                        attemptedAt);
                return claimResult(
                        ChallengePhase3Status.NOT_FOUND,
                        Optional.empty(),
                        "CLAIM_NOT_FOUND");
            }
            if (claim.awardSequence() != acknowledgement.awardSequence()
                    || !MessageDigest.isEqual(
                    claim.awardChainSha256(),
                    acknowledgement.awardChainSha256())) {
                insertClaimAttempt(
                        acknowledgement.claimId(),
                        claim.claimId(),
                        claim.playerId(),
                        "ACK",
                        "CONFLICT",
                        acknowledgementHash,
                        attemptedAt);
                return claimResult(
                        ChallengePhase3Status.CONFLICT,
                        Optional.of(hydrateClaim(claim)),
                        "AWARD_IDENTITY_CONFLICT");
            }
            if ("ACKED".equals(claim.state())) {
                boolean exact = acknowledgement.awardOperationId().equals(
                        claim.awardOperationId())
                        && MessageDigest.isEqual(
                        acknowledgement.awardReceiptSha256(),
                        claim.awardReceiptSha256());
                insertClaimAttempt(
                        acknowledgement.claimId(),
                        claim.claimId(),
                        claim.playerId(),
                        "ACK",
                        exact ? "ALREADY_ACKED" : "CONFLICT",
                        acknowledgementHash,
                        attemptedAt);
                return claimResult(
                        exact
                                ? ChallengePhase3Status.ALREADY_ACKED
                                : ChallengePhase3Status.CONFLICT,
                        Optional.of(hydrateClaim(claim)),
                        exact ? "" : "ACKNOWLEDGEMENT_CONFLICT");
            }
            if (!"PREPARED".equals(claim.state())) {
                insertClaimAttempt(
                        acknowledgement.claimId(),
                        claim.claimId(),
                        claim.playerId(),
                        "ACK",
                        "REJECTED",
                        acknowledgementHash,
                        attemptedAt);
                return claimResult(
                        ChallengePhase3Status.REJECTED,
                        Optional.of(hydrateClaim(claim)),
                        "CLAIM_QUARANTINED");
            }
            if (awardOperationCollision(
                    acknowledgement.awardOperationId(),
                    claim.claimId())) {
                insertClaimAttempt(
                        acknowledgement.claimId(),
                        claim.claimId(),
                        claim.playerId(),
                        "ACK",
                        "CONFLICT",
                        acknowledgementHash,
                        attemptedAt);
                return claimResult(
                        ChallengePhase3Status.CONFLICT,
                        Optional.of(hydrateClaim(claim)),
                        "AWARD_OPERATION_ID_CONFLICT");
            }
            StoredDefinition definition = Objects.requireNonNull(
                    storedDefinition(claim.cycleId(), claim.definitionId()));
            StoredProgress progress = Objects.requireNonNull(storedProgress(
                    claim.playerId(),
                    claim.cycleId(),
                    claim.definitionId()));
            ProgressMath math = progressMath(
                    progress.earnedCents(),
                    progress.claimedRuns(),
                    definition.targetCents());
            if (math.claimableRuns() < 1L
                    || claim.claimedRun() != Math.addExact(progress.claimedRuns(), 1L)) {
                throw new SQLException(
                        "Prepared Challenge claim no longer matches cumulative progress.");
            }

            faultInjector.at(ChallengeStoreFaultInjector.FaultPoint.BEFORE_CLAIM_ACK);
            try (PreparedStatement statement = connection.prepareStatement(
                    """
                    UPDATE challenge_xp_claims
                    SET state = 'ACKED', award_operation_id = ?,
                        award_receipt_sha256 = ?, revision = revision + 1,
                        acknowledged_at_ms = ?, updated_at_ms = ?
                    WHERE claim_id = ? AND state = 'PREPARED'
                    """)) {
                statement.setBytes(
                        1,
                        ChallengeSql.uuidBytes(acknowledgement.awardOperationId()));
                statement.setBytes(2, acknowledgement.awardReceiptSha256());
                statement.setLong(3, attemptedAt);
                statement.setLong(4, attemptedAt);
                statement.setBytes(5, ChallengeSql.uuidBytes(claim.claimId()));
                ChallengeSql.requireOne(
                        statement.executeUpdate(),
                        "acknowledge Challenge XP claim");
            }
            try (PreparedStatement statement = connection.prepareStatement(
                    """
                    UPDATE challenge_progress
                    SET claimed_runs = ?, revision = revision + 1, updated_at_ms = ?
                    WHERE player_uuid = ? AND cycle_id = ? AND definition_id = ?
                      AND claimed_runs = ?
                    """)) {
                statement.setLong(1, claim.claimedRun());
                statement.setLong(2, attemptedAt);
                statement.setBytes(3, ChallengeSql.uuidBytes(claim.playerId()));
                statement.setString(4, claim.cycleId());
                statement.setString(5, claim.definitionId());
                statement.setLong(6, progress.claimedRuns());
                ChallengeSql.requireOne(
                        statement.executeUpdate(),
                        "increment acknowledged Challenge run");
            }
            faultInjector.at(ChallengeStoreFaultInjector.FaultPoint.AFTER_CLAIM_ACK);
            insertClaimAttempt(
                    acknowledgement.claimId(),
                    claim.claimId(),
                    claim.playerId(),
                    "ACK",
                    "ACKED",
                    acknowledgementHash,
                    attemptedAt);
            return claimResult(
                    ChallengePhase3Status.ACKED,
                    Optional.of(hydrateClaim(
                            Objects.requireNonNull(storedClaim(claim.claimId())))),
                    "");
        });
    }

    Optional<ChallengeClaimSnapshot> claim(UUID claimId) throws ChallengeStoreException {
        Objects.requireNonNull(claimId, "claimId");
        ensureOpen();
        try {
            StoredClaim claim = storedClaim(claimId);
            return claim == null
                    ? Optional.empty()
                    : Optional.of(hydrateClaim(claim));
        } catch (SQLException | IllegalArgumentException exception) {
            throw failure(
                    "Could not read Challenge XP claim.",
                    exception,
                    true,
                    "CLAIM_STATE_CORRUPT");
        }
    }

    Optional<ChallengeClaimSnapshot> latestAcknowledgedClaim(UUID playerId)
            throws ChallengeStoreException {
        Objects.requireNonNull(playerId, "playerId");
        ensureOpen();
        try (PreparedStatement statement = connection.prepareStatement(
                claimSelect()
                        + """
                         WHERE player_uuid = ? AND state = 'ACKED'
                         ORDER BY award_sequence DESC
                         LIMIT 1
                         """)) {
            statement.setBytes(1, ChallengeSql.uuidBytes(playerId));
            try (ResultSet result = statement.executeQuery()) {
                return result.next()
                        ? Optional.of(hydrateClaim(storedClaim(result)))
                        : Optional.empty();
            }
        } catch (SQLException | IllegalArgumentException exception) {
            throw failure(
                    "Could not read latest acknowledged Challenge XP claim.",
                    exception,
                    true,
                    "CLAIM_STATE_CORRUPT");
        }
    }

    List<ChallengeClaimSnapshot> pendingClaims(int limit) throws ChallengeStoreException {
        if (limit < 1 || limit > 1_000) {
            throw new IllegalArgumentException(
                    "Pending Challenge claim limit must be between 1 and 1000.");
        }
        ensureOpen();
        List<ChallengeClaimSnapshot> claims = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT claim_id, player_uuid, cycle_id, definition_id, claimed_run,
                       award_sequence, previous_award_chain_sha256,
                       award_chain_sha256, base_xp, adjusted_xp,
                       adjustment_sha256, request_canonical, request_sha256,
                       state, award_operation_id, award_receipt_sha256,
                       failure_code, revision, prepared_at_ms,
                       acknowledged_at_ms, updated_at_ms
                FROM challenge_xp_claims
                WHERE state = 'PREPARED'
                ORDER BY prepared_at_ms, player_uuid, award_sequence
                LIMIT ?
                """)) {
            statement.setInt(1, limit);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    claims.add(hydrateClaim(storedClaim(result)));
                }
            }
            return List.copyOf(claims);
        } catch (SQLException | IllegalArgumentException exception) {
            throw failure(
                    "Could not list pending Challenge XP claims.",
                    exception,
                    true,
                    "CLAIM_STATE_CORRUPT");
        }
    }

    List<ChallengeClaimSnapshot> pendingClaims(UUID playerId, int limit)
            throws ChallengeStoreException {
        Objects.requireNonNull(playerId, "playerId");
        if (limit < 1 || limit > 1_000) {
            throw new IllegalArgumentException(
                    "Pending Challenge claim limit must be between 1 and 1000.");
        }
        ensureOpen();
        List<ChallengeClaimSnapshot> claims = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT claim_id, player_uuid, cycle_id, definition_id, claimed_run,
                       award_sequence, previous_award_chain_sha256,
                       award_chain_sha256, base_xp, adjusted_xp,
                       adjustment_sha256, request_canonical, request_sha256,
                       state, award_operation_id, award_receipt_sha256,
                       failure_code, revision, prepared_at_ms,
                       acknowledged_at_ms, updated_at_ms
                FROM challenge_xp_claims
                WHERE player_uuid = ? AND state = 'PREPARED'
                ORDER BY award_sequence
                LIMIT ?
                """)) {
            statement.setBytes(1, ChallengeSql.uuidBytes(playerId));
            statement.setInt(2, limit);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    claims.add(hydrateClaim(storedClaim(result)));
                }
            }
            return List.copyOf(claims);
        } catch (SQLException | IllegalArgumentException exception) {
            throw failure(
                    "Could not list pending Challenge XP claims for player.",
                    exception,
                    true,
                    "CLAIM_STATE_CORRUPT");
        }
    }

    ChallengeIntegrityReport integrityReport() throws ChallengeStoreException {
        ensureOpen();
        List<String> violations = new ArrayList<>();
        try {
            faultInjector.at(
                    ChallengeStoreFaultInjector.FaultPoint
                            .BEFORE_SEMANTIC_INTEGRITY_CHECK);
            try {
                sqliteIntegrityCheck(connection);
            } catch (SQLException exception) {
                violations.add("SQLITE_INTEGRITY_CHECK_FAILED");
            }
            try {
                ChallengeSchemaMigrator.verifySchema(
                        connection,
                        ChallengeSchema.LATEST_VERSION);
            } catch (SQLException exception) {
                violations.add("SCHEMA_IDENTITY_OR_HISTORY_INVALID");
            }
            try (PreparedStatement statement =
                         connection.prepareStatement("PRAGMA foreign_key_check");
                 ResultSet result = statement.executeQuery()) {
                if (result.next()) {
                    violations.add("FOREIGN_KEY_VIOLATION");
                }
            }
            verifyStreamIntegrity(violations);
            verifySnapshotIntegrity(violations);
            verifyDecisionIntegrity(violations);
            verifyProgressAndClaimIntegrity(violations);
            return new ChallengeIntegrityReport(
                    violations.isEmpty(),
                    violations,
                    Instant.ofEpochMilli(now()));
        } catch (SQLException | RuntimeException exception) {
            throw failure(
                    "Could not reconcile Challenge persistence.",
                    exception,
                    true,
                    "INTEGRITY_CHECK_FAILED");
        }
    }

    void close() throws ChallengeStoreException {
        SQLException failure = null;
        Connection closing = connection;
        connection = null;
        if (closing != null) {
            try {
                if (!closing.isClosed()) {
                    faultInjector.at(
                            ChallengeStoreFaultInjector.FaultPoint
                                    .BEFORE_WAL_CHECKPOINT);
                    try (PreparedStatement statement =
                                 closing.prepareStatement("PRAGMA wal_checkpoint(TRUNCATE)")) {
                        statement.execute();
                    }
                }
            } catch (SQLException exception) {
                failure = exception;
            } finally {
                try {
                    closing.close();
                    faultInjector.at(
                            ChallengeStoreFaultInjector.FaultPoint
                                    .AFTER_CONNECTION_CLOSE);
                } catch (SQLException exception) {
                    if (failure == null) {
                        failure = exception;
                    } else {
                        failure.addSuppressed(exception);
                    }
                }
            }
        }
        try {
            releaseProcessLock();
        } catch (IOException exception) {
            if (failure == null) {
                failure = new SQLException(
                        "Could not release Challenge database process lock.",
                        exception);
            } else {
                failure.addSuppressed(exception);
            }
        }
        if (failure != null) {
            throw failure(
                    "Could not close Challenge persistence cleanly.",
                    failure,
                    false,
                    "SHUTDOWN_FAILURE");
        }
    }

    private void verifyStreamIntegrity(List<String> violations) throws SQLException {
        StoredStreamState stream = storedStreamState();
        if (stream == null) {
            return;
        }
        if (stream.cursor() < stream.activationCutoff()
                || stream.sourceHighWatermark() < stream.cursor()
                || (!"READY".equals(stream.state())
                && !"FAILED".equals(stream.state()))) {
            violations.add("STREAM_STATE_INVALID");
            return;
        }
        long expectedCount = stream.cursor() - stream.activationCutoff();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT COUNT(*), COALESCE(MIN(outbox_sequence), 0),
                       COALESCE(MAX(outbox_sequence), 0)
                FROM challenge_sell_decisions
                """);
             ResultSet result = statement.executeQuery()) {
            if (!result.next()) {
                violations.add("DECISION_SEQUENCE_QUERY_EMPTY");
                return;
            }
            long count = result.getLong(1);
            long minimum = result.getLong(2);
            long maximum = result.getLong(3);
            if (count != expectedCount
                    || (expectedCount > 0L
                    && (minimum != stream.activationCutoff() + 1L
                    || maximum != stream.cursor()))) {
                violations.add("DECISION_SEQUENCE_NOT_CONTIGUOUS");
            }
        }
    }

    private void verifySnapshotIntegrity(List<String> violations) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT cycle_id, reset_epoch, starts_at_ms, ends_at_ms,
                       policy_sha256, snapshot_canonical, snapshot_sha256
                FROM challenge_cycles
                ORDER BY starts_at_ms
                """);
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                try {
                    hydrateCycle(storedCycle(result));
                } catch (SQLException | IllegalArgumentException exception) {
                    violations.add("CYCLE_SNAPSHOT_INVALID");
                    break;
                }
            }
        }
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT event_id, cycle_id, effective_at_ms, selection_sha256,
                       snapshot_canonical, snapshot_sha256
                FROM challenge_selection_events
                ORDER BY selection_sequence
                """);
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                try {
                    hydrateSelection(storedSelection(result));
                } catch (SQLException | IllegalArgumentException exception) {
                    violations.add("SELECTION_SNAPSHOT_INVALID");
                    break;
                }
            }
        }
    }

    private void verifyDecisionIntegrity(List<String> violations) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                decisionSelect() + " ORDER BY outbox_sequence");
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                StoredDecision decision = storedDecision(result);
                if (!MessageDigest.isEqual(
                        codec.sha256(decision.observationCanonical()),
                        decision.observationSha256())
                        || !MessageDigest.isEqual(
                        codec.sha256(decision.decisionCanonical()),
                        decision.decisionSha256())) {
                    violations.add("DECISION_PAYLOAD_HASH_INVALID");
                    return;
                }
                CompletedSellOutboxEvent source = sourceEvent(decision);
                byte[] receiptCanonical = codec.receiptCanonical(source.receipt());
                if (!receiptValidationFailure(source, receiptCanonical).isEmpty()
                        && !"QUARANTINED".equals(decision.disposition())) {
                    violations.add("NON_QUARANTINED_RECEIPT_INVALID");
                    return;
                }
                if (!Arrays.equals(
                        codec.observationCanonical(source),
                        decision.observationCanonical())) {
                    violations.add("DECISION_OBSERVATION_CANONICAL_INVALID");
                    return;
                }
                try {
                    hydrateDecision(decision, false);
                } catch (IllegalArgumentException exception) {
                    violations.add("DECISION_MODEL_INVALID");
                    return;
                }
            }
        }
    }

    private void verifyProgressAndClaimIntegrity(List<String> violations)
            throws SQLException {
        verifyProgressReconciliation(violations);
        if (!violations.isEmpty()) {
            return;
        }
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT 1
                FROM challenge_player_reset_intents reset
                JOIN challenge_xp_claims claim
                  ON claim.player_uuid = reset.player_uuid
                 AND claim.state = 'PREPARED'
                WHERE reset.state = 'PREPARED'
                LIMIT 1
                """);
             ResultSet result = statement.executeQuery()) {
            if (result.next()) {
                violations.add("PLAYER_RESET_CLAIM_OVERLAP");
                return;
            }
        }
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT progress.earned_cents, progress.claimed_runs,
                       definition.target_cents
                FROM challenge_progress progress
                JOIN challenge_cycle_definitions definition
                  ON definition.cycle_id = progress.cycle_id
                 AND definition.definition_id = progress.definition_id
                """);
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                try {
                    progressMath(
                            result.getLong("earned_cents"),
                            result.getLong("claimed_runs"),
                            result.getLong("target_cents"));
                } catch (IllegalArgumentException | ArithmeticException exception) {
                    violations.add("PROGRESS_ARITHMETIC_INVALID");
                    break;
                }
            }
        }
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT progress.player_uuid, progress.cycle_id,
                       progress.definition_id, progress.claimed_runs,
                       COUNT(claim.claim_id) AS acknowledged_count
                FROM challenge_progress progress
                LEFT JOIN challenge_xp_claims claim
                  ON claim.player_uuid = progress.player_uuid
                 AND claim.cycle_id = progress.cycle_id
                 AND claim.definition_id = progress.definition_id
                 AND claim.state = 'ACKED'
                GROUP BY progress.player_uuid, progress.cycle_id,
                         progress.definition_id, progress.claimed_runs
                HAVING progress.claimed_runs != acknowledged_count
                LIMIT 1
                """);
             ResultSet result = statement.executeQuery()) {
            if (result.next()) {
                violations.add("CLAIMED_RUN_COUNT_MISMATCH");
            }
        }
        Map<UUID, Long> lastSequences = new HashMap<>();
        Map<UUID, byte[]> lastHashes = new HashMap<>();
        try (PreparedStatement statement = connection.prepareStatement(
                claimSelect() + " ORDER BY player_uuid, award_sequence");
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                StoredClaim claim = storedClaim(result);
                long expectedSequence = lastSequences.getOrDefault(
                        claim.playerId(),
                        0L) + 1L;
                byte[] expectedPrevious = lastHashes.getOrDefault(
                        claim.playerId(),
                        codec.zeroHash());
                if (claim.awardSequence() != expectedSequence
                        || !MessageDigest.isEqual(
                        expectedPrevious,
                        claim.previousAwardChainSha256())
                        || !MessageDigest.isEqual(
                        codec.sha256(claim.requestCanonical()),
                        claim.requestSha256())) {
                    violations.add("CLAIM_AWARD_CHAIN_SEQUENCE_INVALID");
                    return;
                }
                ChallengeClaimRequest request = new ChallengeClaimRequest(
                        claim.claimId(),
                        claim.playerId(),
                        claim.cycleId(),
                        claim.definitionId(),
                        claim.adjustedXp(),
                        claim.adjustmentSha256());
                byte[] expectedChain = codec.sha256(codec.awardChainCanonical(
                        request,
                        claim.claimedRun(),
                        claim.awardSequence(),
                        claim.baseXp(),
                        expectedPrevious,
                        claim.requestSha256()));
                if (!Arrays.equals(
                        codec.claimRequestCanonical(request),
                        claim.requestCanonical())
                        || !MessageDigest.isEqual(
                        expectedChain,
                        claim.awardChainSha256())) {
                    violations.add("CLAIM_AWARD_CHAIN_HASH_INVALID");
                    return;
                }
                lastSequences.put(claim.playerId(), claim.awardSequence());
                lastHashes.put(claim.playerId(), claim.awardChainSha256());
            }
        }
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT player_uuid, last_award_sequence, last_award_chain_sha256
                FROM challenge_xp_award_heads
                """);
             ResultSet result = statement.executeQuery()) {
            int heads = 0;
            while (result.next()) {
                heads++;
                UUID playerId = ChallengeSql.uuid(result.getBytes("player_uuid"));
                if (lastSequences.getOrDefault(playerId, 0L)
                        != result.getLong("last_award_sequence")
                        || !MessageDigest.isEqual(
                        lastHashes.get(playerId),
                        result.getBytes("last_award_chain_sha256"))) {
                    violations.add("CLAIM_AWARD_HEAD_INVALID");
                    return;
                }
            }
            if (heads != lastSequences.size()) {
                violations.add("CLAIM_AWARD_HEAD_MISSING");
            }
        }
    }

    private void verifyProgressReconciliation(List<String> violations)
            throws SQLException {
        /*
         * A reset cutoff is the Money head the reset read itself, stored on its
         * own intent. It is not folded into the consumer watermark (that raced
         * the consumer), so it may legitimately exceed the watermark; it must
         * still lie within the activated source stream.
         */
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT 1
                FROM challenge_player_reset_intents intent
                JOIN challenge_sell_stream_state stream ON stream.singleton = 1
                WHERE intent.source_database_id != stream.source_database_id
                   OR intent.outbox_cutoff < stream.activation_cutoff
                   OR (intent.completion_cursor IS NOT NULL
                       AND intent.completion_cursor > stream.cursor_sequence)
                LIMIT 1
                """);
             ResultSet result = statement.executeQuery()) {
            if (result.next()) {
                violations.add("PLAYER_RESET_SOURCE_BOUNDARY_INVALID");
                return;
            }
        }
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT 1
                FROM challenge_sell_decisions decision
                WHERE decision.disposition = 'NO_OP'
                  AND decision.reason_code = 'PLAYER_RESET_CUTOFF'
                  AND NOT EXISTS (
                      SELECT 1
                      FROM challenge_player_reset_intents intent
                      WHERE intent.player_uuid = decision.player_uuid
                        AND intent.source_database_id =
                            decision.source_database_id
                        AND intent.outbox_cutoff >=
                            decision.outbox_sequence
                  )
                LIMIT 1
                """);
             ResultSet result = statement.executeQuery()) {
            if (result.next()) {
                violations.add("PLAYER_RESET_SUPPRESSION_UNPROVEN");
                return;
            }
        }
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT 1
                FROM challenge_player_reset_intents intent
                LEFT JOIN challenge_player_resets reset
                  ON reset.reset_id = intent.reset_id
                 AND reset.player_uuid = intent.player_uuid
                WHERE (intent.state = 'COMPLETED'
                       AND reset.reset_sequence IS NULL)
                   OR (intent.state = 'PREPARED'
                       AND reset.reset_sequence IS NOT NULL)
                LIMIT 1
                """);
             ResultSet result = statement.executeQuery()) {
            if (result.next()) {
                violations.add("PLAYER_RESET_INTENT_AUDIT_MISMATCH");
                return;
            }
        }
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT reset.reset_sequence, reset.affected_progress_rows,
                       reset.discarded_cents, COUNT(row.definition_id) AS row_count,
                       COALESCE(SUM(row.discarded_cents), 0) AS row_discarded
                FROM challenge_player_resets reset
                LEFT JOIN challenge_player_reset_rows row
                  ON row.reset_sequence = reset.reset_sequence
                 AND row.player_uuid = reset.player_uuid
                GROUP BY reset.reset_sequence, reset.affected_progress_rows,
                         reset.discarded_cents
                """);
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                if (result.getLong("row_count")
                        != result.getLong("affected_progress_rows")
                        || result.getLong("row_discarded")
                        != result.getLong("discarded_cents")) {
                    violations.add("PLAYER_RESET_AUDIT_MISMATCH");
                    return;
                }
            }
        }

        Map<ProgressIdentity, BigInteger> credits = new HashMap<>();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT decision.player_uuid, credit.cycle_id,
                       credit.definition_id, credit.credited_cents
                FROM challenge_sell_decision_credits credit
                JOIN challenge_sell_decisions decision
                  ON decision.outbox_sequence = credit.outbox_sequence
                ORDER BY credit.outbox_sequence, credit.definition_id
                """);
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                ProgressIdentity identity = new ProgressIdentity(
                        ChallengeSql.uuid(result.getBytes("player_uuid")),
                        result.getString("cycle_id"),
                        result.getString("definition_id"));
                credits.merge(
                        identity,
                        BigInteger.valueOf(result.getLong("credited_cents")),
                        BigInteger::add);
            }
        }

        Map<ProgressIdentity, BigInteger> discarded = new HashMap<>();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT row.player_uuid, row.cycle_id, row.definition_id,
                       row.earned_before_cents, row.claimed_runs_at_reset,
                       row.target_cents, row.earned_after_cents,
                       row.preserved_post_cutoff_cents,
                       row.discarded_cents,
                       definition.target_cents AS definition_target,
                       progress.claimed_runs AS current_claimed_runs,
                       COALESCE((
                           SELECT SUM(credit.credited_cents)
                           FROM challenge_sell_decision_credits credit
                           JOIN challenge_sell_decisions decision
                             ON decision.outbox_sequence =
                                credit.outbox_sequence
                           WHERE decision.player_uuid = row.player_uuid
                             AND decision.source_database_id =
                                intent.source_database_id
                             AND credit.cycle_id = row.cycle_id
                             AND credit.definition_id = row.definition_id
                             AND credit.outbox_sequence >
                                intent.outbox_cutoff
                             AND credit.outbox_sequence <=
                                intent.completion_cursor
                       ), 0) AS expected_preserved
                FROM challenge_player_reset_rows row
                JOIN challenge_player_resets reset
                  ON reset.reset_sequence = row.reset_sequence
                 AND reset.player_uuid = row.player_uuid
                JOIN challenge_player_reset_intents intent
                  ON intent.reset_id = reset.reset_id
                 AND intent.player_uuid = reset.player_uuid
                JOIN challenge_cycle_definitions definition
                  ON definition.cycle_id = row.cycle_id
                 AND definition.definition_id = row.definition_id
                JOIN challenge_progress progress
                  ON progress.player_uuid = row.player_uuid
                 AND progress.cycle_id = row.cycle_id
                 AND progress.definition_id = row.definition_id
                ORDER BY row.reset_sequence, row.cycle_id, row.definition_id
                """);
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                long earnedBefore = result.getLong("earned_before_cents");
                long claimed = result.getLong("claimed_runs_at_reset");
                long target = result.getLong("target_cents");
                long preserved =
                        result.getLong("preserved_post_cutoff_cents");
                long earnedAfter;
                long rowDiscarded;
                try {
                    earnedAfter = Math.addExact(
                            Math.multiplyExact(claimed, target),
                            preserved);
                    rowDiscarded = Math.subtractExact(
                            earnedBefore,
                            earnedAfter);
                } catch (ArithmeticException exception) {
                    violations.add("PLAYER_RESET_ARITHMETIC_INVALID");
                    return;
                }
                if (target != result.getLong("definition_target")
                        || earnedAfter != result.getLong("earned_after_cents")
                        || preserved != result.getLong("expected_preserved")
                        || rowDiscarded != result.getLong("discarded_cents")
                        || rowDiscarded < 0L
                        || claimed > result.getLong("current_claimed_runs")) {
                    violations.add("PLAYER_RESET_ROW_INVALID");
                    return;
                }
                ProgressIdentity identity = new ProgressIdentity(
                        ChallengeSql.uuid(result.getBytes("player_uuid")),
                        result.getString("cycle_id"),
                        result.getString("definition_id"));
                discarded.merge(
                        identity,
                        BigInteger.valueOf(rowDiscarded),
                        BigInteger::add);
            }
        }

        java.util.Set<ProgressIdentity> present = new java.util.HashSet<>();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT player_uuid, cycle_id, definition_id, earned_cents
                FROM challenge_progress
                """);
             ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                ProgressIdentity identity = new ProgressIdentity(
                        ChallengeSql.uuid(result.getBytes("player_uuid")),
                        result.getString("cycle_id"),
                        result.getString("definition_id"));
                BigInteger expected = credits.getOrDefault(
                                identity,
                                BigInteger.ZERO)
                        .subtract(discarded.getOrDefault(
                                identity,
                                BigInteger.ZERO));
                if (expected.signum() < 0
                        || !expected.equals(BigInteger.valueOf(
                        result.getLong("earned_cents")))) {
                    violations.add("PROGRESS_RECEIPT_RECONCILIATION_MISMATCH");
                    return;
                }
                present.add(identity);
            }
        }
        if (!present.containsAll(credits.keySet())
                || !present.containsAll(discarded.keySet())) {
            violations.add("PROGRESS_RECEIPT_PROJECTION_MISSING");
        }
    }

    private StoredStreamState storedStreamState() throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT source_database_id, activation_cutoff, cursor_sequence,
                       source_high_watermark, state, failure_code, revision,
                       created_at_ms, updated_at_ms
                FROM challenge_sell_stream_state
                WHERE singleton = 1
                """);
             ResultSet result = statement.executeQuery()) {
            if (!result.next()) {
                return null;
            }
            StoredStreamState state = new StoredStreamState(
                    result.getString("source_database_id"),
                    result.getLong("activation_cutoff"),
                    result.getLong("cursor_sequence"),
                    result.getLong("source_high_watermark"),
                    result.getString("state"),
                    result.getString("failure_code"),
                    result.getLong("revision"),
                    result.getLong("created_at_ms"),
                    result.getLong("updated_at_ms"));
            if (result.next()) {
                throw new SQLException("Challenge source state has duplicate singleton rows.");
            }
            return state;
        }
    }

    private ChallengeStreamStateSnapshot requireStreamState() throws SQLException {
        StoredStreamState state = storedStreamState();
        if (state == null) {
            throw new SQLException("Challenge source state disappeared.");
        }
        return toSnapshot(state);
    }

    private ChallengeStreamStateSnapshot toSnapshot(StoredStreamState state) {
        return new ChallengeStreamStateSnapshot(
                state.sourceDatabaseId(),
                state.activationCutoff(),
                state.cursor(),
                state.sourceHighWatermark(),
                "READY".equals(state.state())
                        ? ChallengePhase3State.READY
                        : ChallengePhase3State.FAILED,
                state.failureCode());
    }

    private void failStream(String failureCode, long now) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                UPDATE challenge_sell_stream_state
                SET state = 'FAILED', failure_code = ?,
                    revision = revision + 1, updated_at_ms = ?
                WHERE singleton = 1 AND state = 'READY'
                """)) {
            statement.setString(1, failureCode);
            statement.setLong(2, now);
            statement.executeUpdate();
        }
    }

    private ConsumeOutcome streamFailure(String failureCode, long now) throws SQLException {
        failStream(failureCode, now);
        return new ConsumeOutcome(null, failureCode);
    }

    private List<StoredCycle> storedCyclesAt(long timestamp) throws SQLException {
        List<StoredCycle> cycles = new ArrayList<>(1);
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT cycle_id, reset_epoch, starts_at_ms, ends_at_ms,
                       policy_sha256, snapshot_canonical, snapshot_sha256
                FROM challenge_cycles
                WHERE starts_at_ms <= ? AND ? < ends_at_ms
                ORDER BY starts_at_ms
                """)) {
            statement.setLong(1, timestamp);
            statement.setLong(2, timestamp);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    cycles.add(storedCycle(result));
                }
            }
        }
        return List.copyOf(cycles);
    }

    private StoredCycle storedCycle(ResultSet result) throws SQLException {
        return new StoredCycle(
                result.getString("cycle_id"),
                result.getLong("reset_epoch"),
                result.getLong("starts_at_ms"),
                result.getLong("ends_at_ms"),
                result.getBytes("policy_sha256"),
                result.getBytes("snapshot_canonical"),
                result.getBytes("snapshot_sha256"));
    }

    private ChallengeCycleSnapshot hydrateCycle(StoredCycle stored) throws SQLException {
        List<ChallengeSellDefinition> definitions = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT definition_id, target_cents, base_xp, definition_sha256
                FROM challenge_cycle_definitions
                WHERE cycle_id = ?
                ORDER BY definition_id
                """)) {
            statement.setString(1, stored.cycleId());
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    String definitionId = result.getString("definition_id");
                    definitions.add(new ChallengeSellDefinition(
                            definitionId,
                            result.getLong("target_cents"),
                            result.getLong("base_xp"),
                            definitionMaterials(stored.cycleId(), definitionId),
                            result.getBytes("definition_sha256")));
                }
            }
        }
        ChallengeCycleSnapshot snapshot = new ChallengeCycleSnapshot(
                stored.cycleId(),
                stored.resetEpoch(),
                Instant.ofEpochMilli(stored.startsAtMillis()),
                Instant.ofEpochMilli(stored.endsAtMillis()),
                stored.policySha256(),
                definitions);
        byte[] canonical = codec.cycleCanonical(snapshot);
        if (!Arrays.equals(canonical, stored.snapshotCanonical())
                || !MessageDigest.isEqual(
                codec.sha256(canonical),
                stored.snapshotSha256())) {
            throw new SQLException("Challenge cycle snapshot payload is corrupt.");
        }
        return snapshot;
    }

    private List<String> definitionMaterials(String cycleId, String definitionId)
            throws SQLException {
        List<String> materials = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT material_key
                FROM challenge_definition_materials
                WHERE cycle_id = ? AND definition_id = ?
                ORDER BY material_ordinal
                """)) {
            statement.setString(1, cycleId);
            statement.setString(2, definitionId);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    materials.add(result.getString("material_key"));
                }
            }
        }
        return List.copyOf(materials);
    }

    private boolean cycleContains(String cycleId, long timestamp) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT COUNT(*)
                FROM challenge_cycles
                WHERE cycle_id = ? AND starts_at_ms <= ? AND ? < ends_at_ms
                """)) {
            statement.setString(1, cycleId);
            statement.setLong(2, timestamp);
            statement.setLong(3, timestamp);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() && result.getLong(1) == 1L;
            }
        }
    }

    private boolean definitionExists(String cycleId, String definitionId)
            throws SQLException {
        return storedDefinition(cycleId, definitionId) != null;
    }

    private StoredDefinition storedDefinition(String cycleId, String definitionId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT target_cents, base_xp, definition_sha256
                FROM challenge_cycle_definitions
                WHERE cycle_id = ? AND definition_id = ?
                """)) {
            statement.setString(1, cycleId);
            statement.setString(2, definitionId);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return null;
                }
                StoredDefinition definition = new StoredDefinition(
                        result.getLong("target_cents"),
                        result.getLong("base_xp"),
                        result.getBytes("definition_sha256"));
                if (result.next()) {
                    throw new SQLException("Challenge definition identity is ambiguous.");
                }
                return definition;
            }
        }
    }

    private StoredSelection storedEffectiveSelection(String cycleId, long timestamp)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT event_id, cycle_id, effective_at_ms, selection_sha256,
                       snapshot_canonical, snapshot_sha256
                FROM challenge_selection_events
                WHERE cycle_id = ? AND effective_at_ms <= ?
                ORDER BY effective_at_ms DESC, selection_sequence DESC
                LIMIT 1
                """)) {
            statement.setString(1, cycleId);
            statement.setLong(2, timestamp);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? storedSelection(result) : null;
            }
        }
    }

    private StoredSelection storedSelection(ResultSet result) throws SQLException {
        return new StoredSelection(
                ChallengeSql.uuid(result.getBytes("event_id")),
                result.getString("cycle_id"),
                result.getLong("effective_at_ms"),
                result.getBytes("selection_sha256"),
                result.getBytes("snapshot_canonical"),
                result.getBytes("snapshot_sha256"));
    }

    private ChallengeSelectionEvent hydrateSelection(StoredSelection stored)
            throws SQLException {
        List<String> definitions = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT definition_id
                FROM challenge_selection_definitions
                WHERE event_id = ?
                ORDER BY definition_id
                """)) {
            statement.setBytes(1, ChallengeSql.uuidBytes(stored.eventId()));
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    definitions.add(result.getString("definition_id"));
                }
            }
        }
        ChallengeSelectionEvent selection = new ChallengeSelectionEvent(
                stored.eventId(),
                stored.cycleId(),
                Instant.ofEpochMilli(stored.effectiveAtMillis()),
                definitions,
                stored.selectionSha256());
        byte[] canonical = codec.selectionCanonical(selection);
        if (!Arrays.equals(canonical, stored.snapshotCanonical())
                || !MessageDigest.isEqual(
                codec.sha256(canonical),
                stored.snapshotSha256())) {
            throw new SQLException("Challenge selection snapshot payload is corrupt.");
        }
        return selection;
    }

    private List<CreditPlan> creditPlans(
            String cycleId,
            UUID selectionEventId,
            List<CompletedSellReceipt.Line> lines
    ) throws SQLException {
        Map<String, Long> subtotalByMaterial = new HashMap<>();
        for (CompletedSellReceipt.Line line : lines) {
            subtotalByMaterial.put(line.materialKey(), line.subtotal().cents());
        }
        Map<String, Long> credits = new java.util.TreeMap<>();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT selected.definition_id, material.material_key
                FROM challenge_selection_definitions selected
                JOIN challenge_definition_materials material
                  ON material.cycle_id = selected.cycle_id
                 AND material.definition_id = selected.definition_id
                WHERE selected.event_id = ? AND selected.cycle_id = ?
                ORDER BY selected.definition_id, material.material_ordinal
                """)) {
            statement.setBytes(1, ChallengeSql.uuidBytes(selectionEventId));
            statement.setString(2, cycleId);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    String definitionId = result.getString("definition_id");
                    long subtotal = subtotalByMaterial.getOrDefault(
                            result.getString("material_key"),
                            0L);
                    if (subtotal > 0L) {
                        try {
                            credits.merge(definitionId, subtotal, Math::addExact);
                        } catch (ArithmeticException overflow) {
                            throw new SQLException(
                                    "Challenge definition receipt credit overflowed.",
                                    overflow);
                        }
                    }
                }
            }
        }
        return credits.entrySet().stream()
                .map(entry -> new CreditPlan(entry.getKey(), entry.getValue()))
                .toList();
    }

    private StoredProgress storedProgress(
            UUID playerId,
            String cycleId,
            String definitionId
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT earned_cents, claimed_runs, pinned, revision
                FROM challenge_progress
                WHERE player_uuid = ? AND cycle_id = ? AND definition_id = ?
                """)) {
            statement.setBytes(1, ChallengeSql.uuidBytes(playerId));
            statement.setString(2, cycleId);
            statement.setString(3, definitionId);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return null;
                }
                StoredProgress progress = new StoredProgress(
                        result.getLong("earned_cents"),
                        result.getLong("claimed_runs"),
                        result.getInt("pinned") == 1,
                        result.getLong("revision"));
                if (result.next()) {
                    throw new SQLException("Challenge progress identity is ambiguous.");
                }
                return progress;
            }
        }
    }

    private StoredDecision storedDecision(long outboxSequence) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                decisionSelect() + " WHERE outbox_sequence = ?")) {
            statement.setLong(1, outboxSequence);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return null;
                }
                StoredDecision decision = storedDecision(result);
                if (result.next()) {
                    throw new SQLException("Challenge decision sequence is ambiguous.");
                }
                return decision;
            }
        }
    }

    private String decisionSelect() {
        return """
                SELECT outbox_sequence, source_database_id, event_id, receipt_sequence,
                       sale_id, receipt_id, money_operation_id, player_uuid, total_cents,
                       item_manifest_sha256, price_catalog_sha256, completed_at_ms,
                       receipt_sha256, observation_canonical, observation_sha256,
                       disposition, reason_code, cycle_id, selection_event_id,
                       decision_canonical, decision_sha256, decided_at_ms
                FROM challenge_sell_decisions
                """;
    }

    private StoredDecision storedDecision(ResultSet result) throws SQLException {
        byte[] selectionBytes = result.getBytes("selection_event_id");
        return new StoredDecision(
                result.getLong("outbox_sequence"),
                result.getString("source_database_id"),
                ChallengeSql.uuid(result.getBytes("event_id")),
                result.getLong("receipt_sequence"),
                ChallengeSql.uuid(result.getBytes("sale_id")),
                ChallengeSql.uuid(result.getBytes("receipt_id")),
                ChallengeSql.uuid(result.getBytes("money_operation_id")),
                ChallengeSql.uuid(result.getBytes("player_uuid")),
                result.getLong("total_cents"),
                result.getBytes("item_manifest_sha256"),
                result.getString("price_catalog_sha256"),
                result.getLong("completed_at_ms"),
                result.getBytes("receipt_sha256"),
                result.getBytes("observation_canonical"),
                result.getBytes("observation_sha256"),
                result.getString("disposition"),
                result.getString("reason_code"),
                result.getString("cycle_id"),
                selectionBytes == null ? null : ChallengeSql.uuid(selectionBytes),
                result.getBytes("decision_canonical"),
                result.getBytes("decision_sha256"),
                result.getLong("decided_at_ms"));
    }

    private ChallengeReceiptDecision hydrateDecision(
            StoredDecision stored,
            boolean replay
    ) throws SQLException {
        if (!MessageDigest.isEqual(
                codec.sha256(stored.observationCanonical()),
                stored.observationSha256())
                || !MessageDigest.isEqual(
                codec.sha256(stored.decisionCanonical()),
                stored.decisionSha256())) {
            throw new SQLException("Challenge decision payload hash is corrupt.");
        }
        List<ChallengeDecisionCredit> credits = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT definition_id, credited_cents,
                       earned_before_cents, earned_after_cents
                FROM challenge_sell_decision_credits
                WHERE outbox_sequence = ?
                ORDER BY definition_id
                """)) {
            statement.setLong(1, stored.outboxSequence());
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    credits.add(new ChallengeDecisionCredit(
                            result.getString("definition_id"),
                            result.getLong("credited_cents"),
                            result.getLong("earned_before_cents"),
                            result.getLong("earned_after_cents")));
                }
            }
        }
        final ChallengeReceiptDisposition disposition;
        try {
            disposition = ChallengeReceiptDisposition.valueOf(stored.disposition());
        } catch (IllegalArgumentException exception) {
            throw new SQLException("Stored Challenge disposition is invalid.", exception);
        }
        CompletedSellOutboxEvent event = sourceEvent(stored);
        byte[] expectedDecision = codec.decisionCanonical(
                event,
                stored.observationSha256(),
                disposition,
                stored.reasonCode(),
                stored.cycleId(),
                stored.selectionEventId(),
                credits);
        if (!Arrays.equals(expectedDecision, stored.decisionCanonical())) {
            throw new SQLException("Challenge decision canonical payload is inconsistent.");
        }
        return new ChallengeReceiptDecision(
                stored.outboxSequence(),
                stored.eventId(),
                stored.saleId(),
                disposition,
                Optional.ofNullable(stored.cycleId()),
                credits,
                stored.reasonCode(),
                Instant.ofEpochMilli(stored.decidedAtMillis()),
                replay);
    }

    private CompletedSellOutboxEvent sourceEvent(StoredDecision stored)
            throws SQLException {
        List<CompletedSellReceipt.Line> lines = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT line_ordinal, material_key, quantity, subtotal_cents
                FROM challenge_sell_decision_lines
                WHERE outbox_sequence = ?
                ORDER BY line_ordinal
                """)) {
            statement.setLong(1, stored.outboxSequence());
            try (ResultSet result = statement.executeQuery()) {
                int expectedOrdinal = 0;
                while (result.next()) {
                    if (result.getInt("line_ordinal") != expectedOrdinal++) {
                        throw new SQLException(
                                "Challenge receipt line ordinals are not contiguous.");
                    }
                    lines.add(new CompletedSellReceipt.Line(
                            result.getString("material_key"),
                            result.getLong("quantity"),
                            MoneyAmount.ofCents(result.getLong("subtotal_cents"))));
                }
            }
        }
        CompletedSellReceipt receipt = new CompletedSellReceipt(
                stored.receiptSequence(),
                stored.saleId(),
                stored.receiptId(),
                stored.moneyOperationId(),
                stored.playerId(),
                MoneyAmount.ofCents(stored.totalCents()),
                lines,
                stored.itemManifestSha256(),
                stored.priceCatalogSha256(),
                Instant.ofEpochMilli(stored.completedAtMillis()),
                stored.receiptSha256());
        return new CompletedSellOutboxEvent(
                stored.outboxSequence(),
                stored.eventId(),
                receipt);
    }

    private boolean hasDecisionIdentityCollision(CompletedSellOutboxEvent event)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT COUNT(*)
                FROM challenge_sell_decisions
                WHERE outbox_sequence != ?
                  AND (event_id = ? OR sale_id = ? OR receipt_id = ?
                       OR money_operation_id = ?)
                """)) {
            statement.setLong(1, event.sequence());
            statement.setBytes(2, ChallengeSql.uuidBytes(event.eventId()));
            statement.setBytes(3, ChallengeSql.uuidBytes(event.receipt().saleId()));
            statement.setBytes(4, ChallengeSql.uuidBytes(event.receipt().receiptId()));
            statement.setBytes(
                    5,
                    ChallengeSql.uuidBytes(event.receipt().moneyOperationId()));
            try (ResultSet result = statement.executeQuery()) {
                return !result.next() || result.getLong(1) != 0L;
            }
        }
    }

    private StoredClaim storedClaim(UUID claimId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                claimSelect() + " WHERE claim_id = ?")) {
            statement.setBytes(1, ChallengeSql.uuidBytes(claimId));
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return null;
                }
                StoredClaim claim = storedClaim(result);
                if (result.next()) {
                    throw new SQLException("Challenge claim identity is ambiguous.");
                }
                return claim;
            }
        }
    }

    private StoredClaim inFlightClaim(UUID playerId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                claimSelect() + " WHERE player_uuid = ? AND state = 'PREPARED'")) {
            statement.setBytes(1, ChallengeSql.uuidBytes(playerId));
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return null;
                }
                StoredClaim claim = storedClaim(result);
                if (result.next()) {
                    throw new SQLException(
                            "Player has multiple in-flight Challenge claims.");
                }
                return claim;
            }
        }
    }

    private String claimSelect() {
        return """
                SELECT claim_id, player_uuid, cycle_id, definition_id, claimed_run,
                       award_sequence, previous_award_chain_sha256,
                       award_chain_sha256, base_xp, adjusted_xp,
                       adjustment_sha256, request_canonical, request_sha256,
                       state, award_operation_id, award_receipt_sha256,
                       failure_code, revision, prepared_at_ms,
                       acknowledged_at_ms, updated_at_ms
                FROM challenge_xp_claims
                """;
    }

    private StoredClaim storedClaim(ResultSet result) throws SQLException {
        byte[] awardOperation = result.getBytes("award_operation_id");
        Object acknowledged = result.getObject("acknowledged_at_ms");
        return new StoredClaim(
                ChallengeSql.uuid(result.getBytes("claim_id")),
                ChallengeSql.uuid(result.getBytes("player_uuid")),
                result.getString("cycle_id"),
                result.getString("definition_id"),
                result.getLong("claimed_run"),
                result.getLong("award_sequence"),
                result.getBytes("previous_award_chain_sha256"),
                result.getBytes("award_chain_sha256"),
                result.getLong("base_xp"),
                result.getLong("adjusted_xp"),
                result.getBytes("adjustment_sha256"),
                result.getBytes("request_canonical"),
                result.getBytes("request_sha256"),
                result.getString("state"),
                awardOperation == null ? null : ChallengeSql.uuid(awardOperation),
                result.getBytes("award_receipt_sha256"),
                result.getString("failure_code"),
                result.getLong("revision"),
                result.getLong("prepared_at_ms"),
                acknowledged == null ? null : result.getLong("acknowledged_at_ms"),
                result.getLong("updated_at_ms"));
    }

    private ChallengeClaimSnapshot hydrateClaim(StoredClaim stored)
            throws SQLException {
        final ChallengeClaimState state;
        try {
            state = ChallengeClaimState.valueOf(stored.state());
        } catch (IllegalArgumentException exception) {
            throw new SQLException("Stored Challenge claim state is invalid.", exception);
        }
        if (!MessageDigest.isEqual(
                codec.sha256(stored.requestCanonical()),
                stored.requestSha256())) {
            throw new SQLException("Stored Challenge claim request hash is invalid.");
        }
        return new ChallengeClaimSnapshot(
                stored.claimId(),
                stored.playerId(),
                stored.cycleId(),
                stored.definitionId(),
                stored.claimedRun(),
                stored.awardSequence(),
                stored.previousAwardChainSha256(),
                stored.awardChainSha256(),
                stored.baseXp(),
                stored.adjustedXp(),
                state,
                Optional.ofNullable(stored.awardOperationId()),
                stored.awardReceiptSha256() == null
                        ? Optional.empty()
                        : Optional.of(stored.awardReceiptSha256()),
                Instant.ofEpochMilli(stored.preparedAtMillis()),
                stored.acknowledgedAtMillis() == null
                        ? Optional.empty()
                        : Optional.of(Instant.ofEpochMilli(
                        stored.acknowledgedAtMillis())));
    }

    private StoredAwardHead storedAwardHead(UUID playerId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT last_award_sequence, last_award_chain_sha256, revision
                FROM challenge_xp_award_heads
                WHERE player_uuid = ?
                """)) {
            statement.setBytes(1, ChallengeSql.uuidBytes(playerId));
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return null;
                }
                StoredAwardHead head = new StoredAwardHead(
                        result.getLong("last_award_sequence"),
                        result.getBytes("last_award_chain_sha256"),
                        result.getLong("revision"));
                if (result.next()) {
                    throw new SQLException("Challenge award head identity is ambiguous.");
                }
                return head;
            }
        }
    }

    private boolean awardOperationCollision(UUID operationId, UUID claimId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT COUNT(*)
                FROM challenge_xp_claims
                WHERE award_operation_id = ? AND claim_id != ?
                """)) {
            statement.setBytes(1, ChallengeSql.uuidBytes(operationId));
            statement.setBytes(2, ChallengeSql.uuidBytes(claimId));
            try (ResultSet result = statement.executeQuery()) {
                return !result.next() || result.getLong(1) != 0L;
            }
        }
    }

    private void insertClaimAttempt(
            UUID requestedClaimId,
            UUID persistedClaimId,
            UUID playerId,
            String attemptKind,
            String resultCode,
            byte[] payloadHash,
            long attemptedAt
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                INSERT INTO challenge_xp_claim_attempts(
                    requested_claim_id, persisted_claim_id, player_uuid,
                    attempt_kind, result_code, payload_sha256, attempted_at_ms
                ) VALUES (?, ?, ?, ?, ?, ?, ?)
                """)) {
            statement.setBytes(1, ChallengeSql.uuidBytes(requestedClaimId));
            if (persistedClaimId == null) {
                statement.setNull(2, Types.BLOB);
            } else {
                statement.setBytes(2, ChallengeSql.uuidBytes(persistedClaimId));
            }
            if (playerId == null) {
                statement.setNull(3, Types.BLOB);
            } else {
                statement.setBytes(3, ChallengeSql.uuidBytes(playerId));
            }
            statement.setString(4, attemptKind);
            statement.setString(5, resultCode);
            statement.setBytes(6, payloadHash);
            statement.setLong(7, attemptedAt);
            ChallengeSql.requireOne(
                    statement.executeUpdate(),
                    "append Challenge claim attempt");
        }
    }

    private ChallengeClaimResult claimResult(
            ChallengePhase3Status status,
            Optional<ChallengeClaimSnapshot> claim,
            String failureCode
    ) {
        return new ChallengeClaimResult(status, claim, failureCode);
    }

    private ProgressMath progressMath(long earned, long claimedRuns, long target) {
        if (earned < 0L || claimedRuns < 0L || target <= 0L
                || claimedRuns > earned / target) {
            throw new IllegalArgumentException(
                    "Cumulative Challenge progress is inconsistent.");
        }
        long consumed = Math.multiplyExact(claimedRuns, target);
        long outstanding = earned - consumed;
        long claimableRuns = outstanding / target;
        long presented = claimableRuns > 0L ? target : outstanding;
        return new ProgressMath(outstanding, claimableRuns, presented);
    }

    private ChallengeMutationResult mutation(
            ChallengePhase3Status status,
            String failureCode
    ) {
        return new ChallengeMutationResult(status, failureCode);
    }

    private <T> T transaction(String description, TransactionWork<T> work)
            throws ChallengeStoreException {
        ensureOpen();
        boolean originalAutoCommit;
        try {
            originalAutoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
        } catch (SQLException exception) {
            throw failure(
                    "Could not begin transaction to " + description + ".",
                    exception,
                    true,
                    "STORAGE_FAILURE");
        }
        boolean committed = false;
        Throwable pending = null;
        try {
            T result = work.run();
            faultInjector.at(ChallengeStoreFaultInjector.FaultPoint.BEFORE_COMMIT);
            connection.commit();
            committed = true;
            faultInjector.at(ChallengeStoreFaultInjector.FaultPoint.AFTER_COMMIT);
            return result;
        } catch (SQLException | RuntimeException exception) {
            pending = exception;
            if (!committed) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    exception.addSuppressed(rollbackFailure);
                }
            }
            throw failure(
                    "Could not " + description + ".",
                    exception,
                    true,
                    committed ? "COMMIT_OUTCOME_UNKNOWN" : "STORAGE_FAILURE");
        } finally {
            try {
                connection.setAutoCommit(originalAutoCommit);
            } catch (SQLException restoreFailure) {
                if (pending != null) {
                    pending.addSuppressed(restoreFailure);
                } else {
                    logger.log(
                            Level.SEVERE,
                            "Could not restore Challenge SQLite transaction mode.",
                            restoreFailure);
                }
            }
        }
    }

    private boolean preparePathsAndLock() throws IOException {
        if (Files.exists(dataRoot, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.isSymbolicLink(dataRoot)
                    || !Files.isDirectory(dataRoot, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Challenge data root is unsafe.");
            }
        } else {
            Files.createDirectories(dataRoot);
        }
        Path realRoot = dataRoot.toRealPath();
        createSafeSubdirectories(databasePath.getParent(), realRoot);
        boolean exists = Files.exists(databasePath, LinkOption.NOFOLLOW_LINKS);
        if (exists && (Files.isSymbolicLink(databasePath)
                || !Files.isRegularFile(databasePath, LinkOption.NOFOLLOW_LINKS))) {
            throw new IOException("Challenge database path is unsafe.");
        }
        Path lockPath = databasePath.resolveSibling(
                databasePath.getFileName() + ".lock");
        if (Files.exists(lockPath, LinkOption.NOFOLLOW_LINKS)
                && (Files.isSymbolicLink(lockPath)
                || !Files.isRegularFile(lockPath, LinkOption.NOFOLLOW_LINKS))) {
            throw new IOException("Challenge database lock path is unsafe.");
        }
        lockChannel = FileChannel.open(
                lockPath,
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE);
        try {
            processLock = lockChannel.tryLock();
        } catch (OverlappingFileLockException exception) {
            processLock = null;
        }
        if (processLock == null) {
            throw new IOException(
                    "Challenge database is already owned by another process.");
        }
        return !exists;
    }

    private void createSafeSubdirectories(Path target, Path realRoot)
            throws IOException {
        Path current = dataRoot;
        for (Path segment : dataRoot.relativize(target)) {
            current = current.resolve(segment);
            if (Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
                if (Files.isSymbolicLink(current)
                        || !Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException(
                            "Challenge storage directory path is unsafe.");
                }
            } else {
                Files.createDirectory(current);
            }
            if (!current.toRealPath().startsWith(realRoot)) {
                throw new IOException("Challenge storage directory escaped data root.");
            }
        }
    }

    private Connection openConnection(boolean newDatabase) throws SQLException {
        SQLiteConfig sqlite = new SQLiteConfig();
        sqlite.setOpenMode(SQLiteOpenMode.READWRITE);
        if (newDatabase) {
            sqlite.setOpenMode(SQLiteOpenMode.CREATE);
        } else {
            sqlite.resetOpenMode(SQLiteOpenMode.CREATE);
        }
        sqlite.enforceForeignKeys(true);
        sqlite.setBusyTimeout(config.busyTimeoutMillis());
        sqlite.setSharedCache(false);
        sqlite.setTransactionMode(SQLiteConfig.TransactionMode.IMMEDIATE);
        Connection opened = DriverManager.getConnection(
                "jdbc:sqlite:" + databasePath,
                sqlite.toProperties());
        try {
            ChallengeSql.execute(opened, "PRAGMA trusted_schema = OFF");
            if (!newDatabase
                    && (ChallengeSql.queryInt(opened, "PRAGMA application_id")
                    != ChallengeSchema.APPLICATION_ID
                    || ChallengeSql.queryInt(opened, "PRAGMA user_version")
                    != ChallengeSchema.LATEST_VERSION)) {
                throw new SQLException(
                        "Challenge database identity changed after preflight.");
            }
            ChallengeSql.execute(opened, "PRAGMA journal_mode = WAL");
            ChallengeSql.execute(opened, "PRAGMA synchronous = FULL");
            ChallengeSql.execute(opened, "PRAGMA fullfsync = ON");
            ChallengeSql.execute(opened, "PRAGMA recursive_triggers = ON");
            ChallengeSql.execute(opened, "PRAGMA wal_autocheckpoint = 1000");
            verifyPragmas(opened);
            return opened;
        } catch (SQLException | RuntimeException | LinkageError exception) {
            try {
                opened.close();
            } catch (SQLException closeFailure) {
                exception.addSuppressed(closeFailure);
            }
            throw exception;
        }
    }

    private void preflightExistingDatabase() throws SQLException {
        SQLiteConfig sqlite = new SQLiteConfig();
        sqlite.setReadOnly(true);
        sqlite.setOpenMode(SQLiteOpenMode.READONLY);
        sqlite.setBusyTimeout(config.busyTimeoutMillis());
        sqlite.setSharedCache(false);
        try (Connection preflight = DriverManager.getConnection(
                "jdbc:sqlite:" + databasePath,
                sqlite.toProperties())) {
            ChallengeSql.execute(preflight, "PRAGMA trusted_schema = OFF");
            if (ChallengeSql.queryInt(preflight, "PRAGMA application_id")
                    != ChallengeSchema.APPLICATION_ID
                    || ChallengeSql.queryInt(preflight, "PRAGMA user_version")
                    != ChallengeSchema.LATEST_VERSION) {
                throw new SQLException(
                        "Existing Challenge database has unknown schema metadata.");
            }
            sqliteIntegrityCheck(preflight);
            ChallengeSchemaMigrator.verifySchema(
                    preflight,
                    ChallengeSchema.LATEST_VERSION);
        }
    }

    private void verifyPragmas(Connection opened) throws SQLException {
        if (ChallengeSql.queryInt(opened, "PRAGMA foreign_keys") != 1) {
            throw new SQLException("Challenge SQLite foreign keys are disabled.");
        }
        if (ChallengeSql.queryInt(opened, "PRAGMA synchronous") != 2) {
            throw new SQLException("Challenge SQLite synchronous mode is not FULL.");
        }
        if (ChallengeSql.queryInt(opened, "PRAGMA busy_timeout")
                != config.busyTimeoutMillis()) {
            throw new SQLException(
                    "Challenge SQLite busy timeout does not match configuration.");
        }
        if (ChallengeSql.queryInt(opened, "PRAGMA trusted_schema") != 0) {
            throw new SQLException(
                    "Challenge SQLite trusted schema execution is enabled.");
        }
        if (!"wal".equalsIgnoreCase(
                ChallengeSql.queryString(opened, "PRAGMA journal_mode"))) {
            throw new SQLException(
                    "Challenge SQLite WAL mode is a mandatory invariant.");
        }
    }

    private void sqliteIntegrityCheck(Connection opened) throws SQLException {
        try (PreparedStatement statement =
                     opened.prepareStatement("PRAGMA integrity_check");
             ResultSet result = statement.executeQuery()) {
            boolean found = false;
            while (result.next()) {
                found = true;
                if (!"ok".equalsIgnoreCase(result.getString(1))) {
                    throw new SQLException(
                            "SQLite reported Challenge database corruption.");
                }
            }
            if (!found) {
                throw new SQLException(
                        "Challenge SQLite integrity check returned no result.");
            }
        }
    }

    private void closeAfterFailure(Throwable original) {
        Connection opened = connection;
        connection = null;
        if (opened != null) {
            try {
                opened.close();
            } catch (SQLException closeFailure) {
                original.addSuppressed(closeFailure);
            }
        }
        try {
            releaseProcessLock();
        } catch (IOException closeFailure) {
            original.addSuppressed(closeFailure);
        }
    }

    private void releaseProcessLock() throws IOException {
        IOException failure = null;
        if (processLock != null) {
            try {
                processLock.release();
            } catch (IOException exception) {
                failure = exception;
            } finally {
                processLock = null;
            }
        }
        if (lockChannel != null) {
            try {
                lockChannel.close();
            } catch (IOException exception) {
                if (failure == null) {
                    failure = exception;
                } else {
                    failure.addSuppressed(exception);
                }
            } finally {
                lockChannel = null;
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    private void ensureOpen() throws ChallengeStoreException {
        try {
            if (connection == null || connection.isClosed()) {
                throw failure(
                        "Challenge persistence is not open.",
                        null,
                        true,
                        "STORAGE_NOT_OPEN");
            }
        } catch (SQLException exception) {
            throw failure(
                    "Could not inspect Challenge persistence state.",
                    exception,
                    true,
                    "STORAGE_FAILURE");
        }
    }

    private long now() {
        return Math.max(0L, clock.millis());
    }

    private void validateIdentifier(String value, String description) {
        if (value == null || !value.matches("[a-z0-9][a-z0-9_.:-]{0,95}")) {
            throw new IllegalArgumentException("Invalid Challenge " + description + ".");
        }
    }

    private ChallengeStoreException failure(
            String message,
            Throwable cause,
            boolean fatal,
            String failureCode
    ) {
        return new ChallengeStoreException(message, cause, fatal, failureCode);
    }

    @FunctionalInterface
    private interface TransactionWork<T> {
        T run() throws SQLException;
    }

    private record StoredStreamState(
            String sourceDatabaseId,
            long activationCutoff,
            long cursor,
            long sourceHighWatermark,
            String state,
            String failureCode,
            long revision,
            long createdAtMillis,
            long updatedAtMillis
    ) {
    }

    private record StoredCycle(
            String cycleId,
            long resetEpoch,
            long startsAtMillis,
            long endsAtMillis,
            byte[] policySha256,
            byte[] snapshotCanonical,
            byte[] snapshotSha256
    ) {
    }

    private record StoredSelection(
            UUID eventId,
            String cycleId,
            long effectiveAtMillis,
            byte[] selectionSha256,
            byte[] snapshotCanonical,
            byte[] snapshotSha256
    ) {
    }

    private record StoredDefinition(
            long targetCents,
            long baseXp,
            byte[] definitionSha256
    ) {
    }

    private record StoredProgress(
            long earnedCents,
            long claimedRuns,
            boolean pinned,
            long revision
    ) {
    }

    private record ProgressIdentity(
            UUID playerId,
            String cycleId,
            String definitionId
    ) {
    }

    private record StoredDecision(
            long outboxSequence,
            String sourceDatabaseId,
            UUID eventId,
            long receiptSequence,
            UUID saleId,
            UUID receiptId,
            UUID moneyOperationId,
            UUID playerId,
            long totalCents,
            byte[] itemManifestSha256,
            String priceCatalogSha256,
            long completedAtMillis,
            byte[] receiptSha256,
            byte[] observationCanonical,
            byte[] observationSha256,
            String disposition,
            String reasonCode,
            String cycleId,
            UUID selectionEventId,
            byte[] decisionCanonical,
            byte[] decisionSha256,
            long decidedAtMillis
    ) {
    }

    private record CreditPlan(String definitionId, long creditCents) {
    }

    private record ResetPlan(
            String cycleId,
            String definitionId,
            long earnedBeforeCents,
            long claimedRuns,
            long targetCents,
            long earnedAfterCents,
            long preservedPostCutoffCents,
            long discardedCents
    ) {
    }

    private record StoredClaim(
            UUID claimId,
            UUID playerId,
            String cycleId,
            String definitionId,
            long claimedRun,
            long awardSequence,
            byte[] previousAwardChainSha256,
            byte[] awardChainSha256,
            long baseXp,
            long adjustedXp,
            byte[] adjustmentSha256,
            byte[] requestCanonical,
            byte[] requestSha256,
            String state,
            UUID awardOperationId,
            byte[] awardReceiptSha256,
            String failureCode,
            long revision,
            long preparedAtMillis,
            Long acknowledgedAtMillis,
            long updatedAtMillis
    ) {
    }

    private record StoredAwardHead(
            long lastAwardSequence,
            byte[] lastAwardChainSha256,
            long revision
    ) {
    }

    private record ConsumeOutcome(
            ChallengeReceiptDecision decision,
            String failureCode
    ) {
    }

    private record ProgressMath(
            long outstandingCents,
            long claimableRuns,
            long presentedProgress
    ) {
    }
}
