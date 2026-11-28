package com.shotzok.core;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteOpenMode;

/**
 * Dedicated RTP durability boundary. PREPARED rows are intentionally effective
 * cooldowns: after an ambiguous crash they fail closed instead of permitting a
 * second teleport.
 */
final class RtpCooldownRepository {
    enum State {
        NEW,
        STARTING,
        READY,
        FAILED,
        CLOSING,
        CLOSED
    }

    private final Path database;
    private final int busyTimeoutMillis;
    private final ThreadPoolExecutor executor;
    private final Map<UUID, CooldownEntry> cache = new ConcurrentHashMap<>();
    private final AtomicReference<State> state = new AtomicReference<>(State.NEW);

    RtpCooldownRepository(Path database, int busyTimeoutMillis, int queueCapacity) {
        this.database = Objects.requireNonNull(database, "database");
        this.busyTimeoutMillis = busyTimeoutMillis;
        this.executor = new ThreadPoolExecutor(
                1,
                1,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(queueCapacity),
                runnable -> {
                    Thread thread = new Thread(runnable, "shotzok-rtp-cooldowns");
                    thread.setDaemon(false);
                    return thread;
                },
                new ThreadPoolExecutor.AbortPolicy());
    }

    CompletableFuture<Void> open(long nowMillis) {
        if (!state.compareAndSet(State.NEW, State.STARTING)) {
            return CompletableFuture.failedFuture(
                    new IllegalStateException("RTP cooldown repository already started."));
        }
        return submitStarting(() -> {
            try {
                Path parent = database.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                Class.forName("org.sqlite.JDBC");
                try (Connection connection = openConnection()) {
                    requireWal(connection);
                    migrate(connection);
                    requireIntegrity(connection);
                    load(connection, nowMillis);
                }
                state.set(State.READY);
                return null;
            } catch (IOException | ClassNotFoundException | SQLException exception) {
                state.set(State.FAILED);
                throw new IllegalStateException(
                        "Could not establish RTP cooldown integrity.", exception);
            }
        });
    }

    State state() {
        return state.get();
    }

    boolean ready() {
        return state.get() == State.READY;
    }

    long remainingMillis(UUID playerId, long nowMillis) {
        CooldownEntry entry = cache.get(playerId);
        if (entry == null) {
            return 0L;
        }
        long remaining = Math.max(0L, entry.expiresAtMillis() - nowMillis);
        if (remaining == 0L) {
            cache.remove(playerId, entry);
        }
        return remaining;
    }

    CompletableFuture<Boolean> prepare(
            UUID playerId,
            UUID operationId,
            long expiresAtMillis,
            long nowMillis
    ) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(operationId, "operationId");
        if (expiresAtMillis <= nowMillis) {
            return CompletableFuture.failedFuture(
                    new IllegalArgumentException("Cooldown expiry must be in the future."));
        }
        return submitReady(() -> {
            try (Connection connection = openConnection();
                    PreparedStatement statement = connection.prepareStatement("""
                            INSERT INTO rtp_cooldowns(
                                player_uuid, operation_uuid, expires_at_ms, state, updated_at_ms
                            ) VALUES (?, ?, ?, 'PREPARED', ?)
                            ON CONFLICT(player_uuid) DO UPDATE SET
                                operation_uuid = excluded.operation_uuid,
                                expires_at_ms = excluded.expires_at_ms,
                                state = 'PREPARED',
                                updated_at_ms = excluded.updated_at_ms
                            """)) {
                statement.setString(1, playerId.toString());
                statement.setString(2, operationId.toString());
                statement.setLong(3, expiresAtMillis);
                statement.setLong(4, nowMillis);
                if (statement.executeUpdate() != 1) {
                    throw new SQLException("RTP cooldown prepare changed an unexpected row count.");
                }
                cache.put(playerId, new CooldownEntry(operationId, expiresAtMillis, false));
                return true;
            }
        });
    }

    CompletableFuture<Boolean> commit(
            UUID playerId,
            UUID operationId,
            long nowMillis
    ) {
        return submitReady(() -> {
            try (Connection connection = openConnection();
                    PreparedStatement statement = connection.prepareStatement("""
                            UPDATE rtp_cooldowns
                            SET state = 'COMMITTED', updated_at_ms = ?
                            WHERE player_uuid = ? AND operation_uuid = ?
                            """)) {
                statement.setLong(1, nowMillis);
                statement.setString(2, playerId.toString());
                statement.setString(3, operationId.toString());
                if (statement.executeUpdate() != 1) {
                    throw new SQLException("RTP cooldown commit did not match its prepared row.");
                }
                cache.computeIfPresent(playerId, (ignored, entry) ->
                        entry.operationId().equals(operationId)
                                ? new CooldownEntry(operationId, entry.expiresAtMillis(), true)
                                : entry);
                return true;
            }
        });
    }

    CompletableFuture<Boolean> abort(UUID playerId, UUID operationId) {
        return submitReady(() -> {
            try (Connection connection = openConnection();
                    PreparedStatement statement = connection.prepareStatement("""
                            DELETE FROM rtp_cooldowns
                            WHERE player_uuid = ? AND operation_uuid = ? AND state = 'PREPARED'
                            """)) {
                statement.setString(1, playerId.toString());
                statement.setString(2, operationId.toString());
                boolean removed = statement.executeUpdate() == 1;
                if (removed) {
                    cache.computeIfPresent(playerId, (ignored, entry) ->
                            entry.operationId().equals(operationId) ? null : entry);
                }
                return removed;
            }
        });
    }

    CompletableFuture<Integer> cleanup(long nowMillis) {
        return submitReady(() -> {
            int removed;
            try (Connection connection = openConnection();
                    PreparedStatement statement = connection.prepareStatement("""
                            DELETE FROM rtp_cooldowns WHERE expires_at_ms <= ?
                            """)) {
                statement.setLong(1, nowMillis);
                removed = statement.executeUpdate();
            }
            cache.entrySet().removeIf(entry -> entry.getValue().expiresAtMillis() <= nowMillis);
            return removed;
        });
    }

    CompletableFuture<Void> close() {
        State previous = state.getAndSet(State.CLOSING);
        if (previous == State.CLOSED || previous == State.CLOSING) {
            return CompletableFuture.completedFuture(null);
        }
        CompletableFuture<Void> drained;
        try {
            drained = CompletableFuture.runAsync(() -> {
            }, executor);
        } catch (RejectedExecutionException exception) {
            drained = CompletableFuture.completedFuture(null);
        }
        return drained.whenComplete((ignored, failure) -> {
            executor.shutdown();
            state.set(State.CLOSED);
        });
    }

    boolean awaitClosed(Duration timeout) throws InterruptedException {
        executor.shutdown();
        boolean closed = executor.awaitTermination(timeout.toMillis(), TimeUnit.MILLISECONDS);
        if (closed) {
            state.set(State.CLOSED);
        }
        return closed;
    }

    private Connection openConnection() throws SQLException {
        SQLiteConfig sqlite = new SQLiteConfig();
        sqlite.setOpenMode(SQLiteOpenMode.READWRITE);
        sqlite.setOpenMode(SQLiteOpenMode.CREATE);
        sqlite.enforceForeignKeys(true);
        sqlite.setBusyTimeout(busyTimeoutMillis);
        sqlite.setSharedCache(false);
        sqlite.setTransactionMode(SQLiteConfig.TransactionMode.IMMEDIATE);
        Connection connection = DriverManager.getConnection(
                "jdbc:sqlite:" + database, sqlite.toProperties());
        try {
            try (Statement statement = connection.createStatement()) {
                statement.execute("PRAGMA foreign_keys=ON");
                statement.execute("PRAGMA synchronous=FULL");
                statement.execute("PRAGMA busy_timeout=" + busyTimeoutMillis);
            }
            return connection;
        } catch (SQLException exception) {
            try {
                connection.close();
            } catch (SQLException closeFailure) {
                exception.addSuppressed(closeFailure);
            }
            throw exception;
        }
    }

    private static void requireWal(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery("PRAGMA journal_mode=WAL")) {
            if (!result.next() || !"wal".equalsIgnoreCase(result.getString(1))) {
                throw new SQLException("RTP cooldown database could not enter WAL mode.");
            }
        }
    }

    private static void migrate(Connection connection) throws SQLException {
        boolean oldAutoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try (Statement statement = connection.createStatement()) {
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS rtp_schema (
                        singleton INTEGER PRIMARY KEY CHECK(singleton = 1),
                        version INTEGER NOT NULL CHECK(version = 1)
                    ) STRICT
                    """);
            statement.execute("""
                    INSERT OR IGNORE INTO rtp_schema(singleton, version) VALUES(1, 1)
                    """);
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS rtp_cooldowns (
                        player_uuid TEXT PRIMARY KEY NOT NULL,
                        operation_uuid TEXT NOT NULL UNIQUE,
                        expires_at_ms INTEGER NOT NULL CHECK(expires_at_ms > 0),
                        state TEXT NOT NULL CHECK(state IN ('PREPARED', 'COMMITTED')),
                        updated_at_ms INTEGER NOT NULL CHECK(updated_at_ms > 0)
                    ) STRICT
                    """);
            try (ResultSet result = statement.executeQuery(
                    "SELECT version FROM rtp_schema WHERE singleton = 1")) {
                if (!result.next() || result.getInt(1) != 1 || result.next()) {
                    throw new SQLException("Unsupported or ambiguous RTP cooldown schema.");
                }
            }
            connection.commit();
        } catch (SQLException exception) {
            connection.rollback();
            throw exception;
        } finally {
            connection.setAutoCommit(oldAutoCommit);
        }
    }

    private static void requireIntegrity(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery("PRAGMA quick_check")) {
            if (!result.next() || !"ok".equalsIgnoreCase(result.getString(1))
                    || result.next()) {
                throw new SQLException("RTP cooldown SQLite integrity check failed.");
            }
        }
    }

    private void load(Connection connection, long nowMillis) throws SQLException {
        try (PreparedStatement cleanup = connection.prepareStatement(
                "DELETE FROM rtp_cooldowns WHERE expires_at_ms <= ?")) {
            cleanup.setLong(1, nowMillis);
            cleanup.executeUpdate();
        }
        Map<UUID, CooldownEntry> loaded = new ConcurrentHashMap<>();
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT player_uuid, operation_uuid, expires_at_ms, state
                FROM rtp_cooldowns
                """);
                ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                UUID playerId;
                UUID operationId;
                try {
                    playerId = UUID.fromString(result.getString(1));
                    operationId = UUID.fromString(result.getString(2));
                } catch (IllegalArgumentException exception) {
                    throw new SQLException("Malformed UUID in RTP cooldown database.", exception);
                }
                long expiry = result.getLong(3);
                String rowState = result.getString(4);
                CooldownEntry previous = loaded.put(
                        playerId,
                        new CooldownEntry(
                                operationId, expiry, "COMMITTED".equals(rowState)));
                if (previous != null) {
                    throw new SQLException("Duplicate RTP cooldown owner.");
                }
            }
        }
        cache.clear();
        cache.putAll(loaded);
    }

    private <T> CompletableFuture<T> submitStarting(SqlSupplier<T> action) {
        return submit(action, false);
    }

    private <T> CompletableFuture<T> submitReady(SqlSupplier<T> action) {
        if (state.get() != State.READY) {
            return CompletableFuture.failedFuture(
                    new IllegalStateException("RTP cooldown repository is unavailable."));
        }
        return submit(action, true);
    }

    private <T> CompletableFuture<T> submit(SqlSupplier<T> action, boolean requireReady) {
        CompletableFuture<T> future = new CompletableFuture<>();
        try {
            executor.execute(() -> {
                try {
                    future.complete(action.get());
                } catch (Throwable failure) {
                    future.completeExceptionally(failure);
                }
            });
        } catch (RejectedExecutionException exception) {
            future.completeExceptionally(exception);
        }
        return future;
    }

    private record CooldownEntry(
            UUID operationId,
            long expiresAtMillis,
            boolean committed
    ) {
    }

    @FunctionalInterface
    private interface SqlSupplier<T> {
        T get() throws Exception;
    }
}
