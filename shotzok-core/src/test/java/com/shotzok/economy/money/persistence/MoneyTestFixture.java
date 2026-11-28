package com.shotzok.economy.money.persistence;

import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.MoneyShutdownReport;
import com.shotzok.economy.money.MoneyStartupResult;
import com.shotzok.economy.money.config.MoneyConfig;
import com.shotzok.economy.money.config.MoneyIntegrityMode;
import com.shotzok.economy.money.routing.MoneyRoutingGate;
import com.shotzok.economy.money.routing.MoneyRoutingReport;
import com.shotzok.economy.money.routing.MoneyRoutingStatus;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

final class MoneyTestFixture implements AutoCloseable {
    static final Instant NOW = Instant.parse("2026-07-30T12:34:56Z");
    static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    static final long MAXIMUM_BALANCE_CENTS = 10_000_000_000L;
    static final long MAXIMUM_TRANSACTION_CENTS = 1_000_000_000L;

    private final Path root;
    private final MoneyConfig config;
    private final MoneyRoutingGate gate;
    private final Logger logger;
    private final MoneyStoreFaultInjector faultInjector;
    private SQLiteMoneyService service;
    private Clock clock = CLOCK;

    private MoneyTestFixture(
            Path root,
            MoneyConfig config,
            MoneyRoutingGate gate,
            MoneyStoreFaultInjector faultInjector
    ) {
        this.root = root.resolve("Money database with spaces");
        try {
            Files.createDirectories(this.root);
        } catch (IOException exception) {
            throw new UncheckedIOException("Could not create Money test data root.", exception);
        }
        this.config = config;
        this.gate = gate;
        this.faultInjector = faultInjector;
        this.logger = Logger.getAnonymousLogger();
        this.logger.setLevel(Level.OFF);
        this.service = newService();
    }

    static MoneyTestFixture ready(Path temporaryDirectory) {
        return ready(temporaryDirectory, MoneyStoreFaultInjector.NONE);
    }

    static MoneyTestFixture withClock(Path temporaryDirectory, Clock clock) {
        MoneyTestFixture fixture = ready(temporaryDirectory);
        fixture.service.shutdown();
        fixture.clock = clock;
        fixture.service = fixture.newService();
        return fixture;
    }

    static MoneyTestFixture ready(
            Path temporaryDirectory,
            MoneyStoreFaultInjector faultInjector
    ) {
        return withConfig(temporaryDirectory, defaultConfig(), faultInjector);
    }

    static MoneyTestFixture withConfig(
            Path temporaryDirectory,
            MoneyConfig config
    ) {
        return withConfig(temporaryDirectory, config, MoneyStoreFaultInjector.NONE);
    }

    static MoneyTestFixture withConfig(
            Path temporaryDirectory,
            MoneyConfig config,
            MoneyStoreFaultInjector faultInjector
    ) {
        MoneyRoutingGate gate = new MoneyRoutingGate();
        gate.update(new MoneyRoutingReport(
                MoneyRoutingStatus.SAFE,
                NOW,
                List.of(),
                List.of()));
        return new MoneyTestFixture(
                temporaryDirectory,
                config,
                gate,
                faultInjector);
    }

    static MoneyTestFixture withGate(
            Path temporaryDirectory,
            MoneyRoutingGate gate
    ) {
        return new MoneyTestFixture(
                temporaryDirectory,
                defaultConfig(),
                gate,
                MoneyStoreFaultInjector.NONE);
    }

    static MoneyConfig defaultConfig() {
        return new MoneyConfig(
                true,
                "Money",
                "$",
                MoneyAmount.ZERO,
                MoneyAmount.ofCents(MAXIMUM_BALANCE_CENTS),
                MoneyAmount.ofCents(MAXIMUM_TRANSACTION_CENTS),
                250,
                true,
                8_192,
                10_000,
                MoneyIntegrityMode.QUICK,
                true,
                true,
                3);
    }

    MoneyStartupResult start() throws Exception {
        return await(service.start());
    }

    MoneyStartupResult restart() throws Exception {
        MoneyShutdownReport report = service.shutdown();
        if (report.timedOut()) {
            throw new IllegalStateException("Money fixture shutdown timed out.");
        }
        service = newService();
        return start();
    }

    SQLiteMoneyService service() {
        return service;
    }

    MoneyRoutingGate gate() {
        return gate;
    }

    Path root() {
        return root;
    }

    Path databasePath() {
        return root.resolve("data").resolve("economy").resolve("money.db");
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

    Connection openInspectionConnection() throws Exception {
        Class.forName("org.sqlite.JDBC");
        Connection connection = DriverManager.getConnection("jdbc:sqlite:" + databasePath());
        try (Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA busy_timeout = 1000");
            statement.execute("PRAGMA foreign_keys = ON");
        }
        return connection;
    }

    MoneyShutdownReport shutdown() {
        return service.shutdown();
    }

    /** Starts a fresh service after {@link #shutdown()}, e.g. once the file was edited offline. */
    MoneyStartupResult startAfterShutdown() throws Exception {
        service = newService();
        return start();
    }

    @Override
    public void close() {
        service.shutdown();
    }

    static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(15, TimeUnit.SECONDS);
    }

    private SQLiteMoneyService newService() {
        return new SQLiteMoneyService(
                root,
                config,
                gate,
                logger,
                clock,
                faultInjector);
    }
}
