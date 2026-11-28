package com.shotzok.economy.sell;

import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.MoneyServiceState;
import com.shotzok.economy.money.MoneyShutdownReport;
import com.shotzok.economy.money.MoneyStartupResult;
import com.shotzok.economy.money.config.MoneyConfig;
import com.shotzok.economy.money.config.MoneyIntegrityMode;
import com.shotzok.economy.money.persistence.SQLiteMoneyService;
import com.shotzok.economy.money.routing.MoneyRoutingGate;
import com.shotzok.economy.money.routing.MoneyRoutingReport;
import com.shotzok.economy.money.routing.MoneyRoutingStatus;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

final class SellPersistenceTestFixture implements AutoCloseable {
    private static final long MAXIMUM_BALANCE_CENTS = 10_000_000_000L;
    private static final long MAXIMUM_TRANSACTION_CENTS = 1_000_000_000L;

    private final Path root;
    private MoneyConfig config;
    private final MoneyRoutingGate gate;
    private final Logger logger;
    private SQLiteMoneyService service;

    private SellPersistenceTestFixture(
            Path temporaryDirectory,
            MoneyConfig config
    ) throws Exception {
        this.root = temporaryDirectory.resolve("Sell database with spaces");
        Files.createDirectories(root);
        this.config = config;
        this.gate = new MoneyRoutingGate();
        gate.update(new MoneyRoutingReport(
                MoneyRoutingStatus.SAFE,
                Instant.parse("2026-07-30T12:34:56Z"),
                List.of(),
                List.of()));
        this.logger = Logger.getAnonymousLogger();
        logger.setLevel(Level.OFF);
        logger.setUseParentHandlers(false);
        this.service = newService();
        MoneyStartupResult startup = await(service.start());
        if (!startup.storageHealthy() || startup.state() != MoneyServiceState.READY) {
            throw new IllegalStateException("Sell persistence fixture did not start: " + startup);
        }
    }

    static SellPersistenceTestFixture ready(Path temporaryDirectory) throws Exception {
        return new SellPersistenceTestFixture(temporaryDirectory, defaultConfig());
    }

    static SellPersistenceTestFixture ready(
            Path temporaryDirectory,
            MoneyConfig config
    ) throws Exception {
        return new SellPersistenceTestFixture(temporaryDirectory, config);
    }

    SellPersistenceService sells() {
        return service;
    }

    SQLiteMoneyService money() {
        return service;
    }

    MoneyStartupResult restart() throws Exception {
        return restart(config);
    }

    MoneyStartupResult restart(MoneyConfig nextConfig) throws Exception {
        MoneyShutdownReport shutdown = service.shutdown();
        if (shutdown.timedOut()) {
            throw new IllegalStateException("Sell persistence fixture shutdown timed out.");
        }
        config = nextConfig;
        service = newService();
        return await(service.start());
    }

    long queryLong(String sql) throws Exception {
        try (Connection connection = openInspectionConnection();
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(sql)) {
            if (!result.next()) {
                throw new SQLException("Query returned no row: " + sql);
            }
            long value = result.getLong(1);
            if (result.next()) {
                throw new SQLException("Query returned more than one row: " + sql);
            }
            return value;
        }
    }

    String queryString(String sql) throws Exception {
        try (Connection connection = openInspectionConnection();
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(sql)) {
            if (!result.next()) {
                throw new SQLException("Query returned no row: " + sql);
            }
            String value = result.getString(1);
            if (result.next()) {
                throw new SQLException("Query returned more than one row: " + sql);
            }
            return value;
        }
    }

    void executeSql(String sql) throws Exception {
        try (Connection connection = openInspectionConnection();
             Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    @Override
    public void close() {
        service.shutdown();
    }

    static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(15, TimeUnit.SECONDS);
    }

    private Connection openInspectionConnection() throws Exception {
        Class.forName("org.sqlite.JDBC");
        Connection connection = DriverManager.getConnection("jdbc:sqlite:" + databasePath());
        try (Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA busy_timeout = 1000");
            statement.execute("PRAGMA foreign_keys = ON");
        }
        return connection;
    }

    private Path databasePath() {
        return root.resolve("data").resolve("economy").resolve("money.db");
    }

    private SQLiteMoneyService newService() {
        return new SQLiteMoneyService(root, config, gate, logger);
    }

    static MoneyConfig config(long maximumBalanceCents, long maximumTransactionCents) {
        return new MoneyConfig(
                true,
                "Money",
                "$",
                MoneyAmount.ZERO,
                MoneyAmount.ofCents(maximumBalanceCents),
                MoneyAmount.ofCents(maximumTransactionCents),
                250,
                true,
                8_192,
                10_000,
                MoneyIntegrityMode.QUICK,
                true,
                true,
                3);
    }

    private static MoneyConfig defaultConfig() {
        return config(MAXIMUM_BALANCE_CENTS, MAXIMUM_TRANSACTION_CENTS);
    }
}
