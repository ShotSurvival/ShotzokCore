package com.shotzok.economy.money;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.auction.AuctionPersistenceService;
import com.shotzok.economy.money.config.MoneyConfig;
import com.shotzok.economy.money.config.MoneyConfigLoader;
import com.shotzok.economy.money.persistence.SQLiteMoneyService;
import com.shotzok.economy.money.routing.MoneyRoutingGate;
import com.shotzok.economy.money.routing.MoneyRoutingInspector;
import com.shotzok.economy.money.routing.MoneyRoutingReport;
import com.shotzok.economy.money.routing.MoneyRoutingStatus;
import com.shotzok.economy.money.routing.PaperMoneyCommandRouteProbe;
import com.shotzok.economy.sell.SellPersistenceService;
import com.shotzok.economy.operations.AuctionOperatorService;
import com.shotzok.economy.operations.MoneyOperatorService;
import io.papermc.paper.command.brigadier.Commands;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import java.util.logging.Level;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.event.server.PluginEnableEvent;
import org.bukkit.event.server.ServiceRegisterEvent;
import org.bukkit.event.server.ServiceUnregisterEvent;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.scheduler.BukkitTask;

/**
 * Paper lifecycle adapter for the internal Money service. It deliberately does
 * not register commands, Vault services, or any player-facing route.
 */
public final class ShotzokMoneyModule implements Listener {
    private static final String EXCELLENT_ECONOMY_API =
            "su.nightexpress.excellenteconomy.api.ExcellentEconomyAPI";
    private static final String VAULT_ECONOMY =
            "net.milkbowl.vault.economy.Economy";
    private static final String VAULT2_ECONOMY =
            "net.milkbowl.vault2.economy.Economy";

    private final ShotzokCorePlugin plugin;
    private final MoneyRoutingGate routingGate = new MoneyRoutingGate();
    private final PaperMoneyCommandRouteProbe paperCommandProbe =
            new PaperMoneyCommandRouteProbe();
    private final CompletableFuture<MoneyStartupResult> startupResult =
            new CompletableFuture<>();
    private MoneyConfig config;
    private volatile SQLiteMoneyService service;
    private volatile int bankTaxPeriodDays = 1;
    private volatile MoneyRoutingInspector routingInspector;
    private BukkitTask routingWatchTask;
    private volatile boolean commandRoutesObserved;
    private MoneyRoutingStatus lastLoggedStatus;
    private List<String> lastLoggedFindings = List.of();

    public ShotzokMoneyModule(ShotzokCorePlugin plugin) {
        this.plugin = plugin;
    }

    public void onEnable() {
        MoneyConfig config;
        try {
            config = new MoneyConfigLoader(plugin).load();
        } catch (IOException | RuntimeException exception) {
            startupResult.complete(new MoneyStartupResult(
                    MoneyServiceState.FAILED,
                    null,
                    "CONFIG_INVALID",
                    "economy.yml could not be validated"));
            plugin.getLogger().log(
                    Level.SEVERE,
                    "Money is unavailable because economy.yml could not be validated.",
                    exception);
            return;
        }
        if (!config.enabled()) {
            startupResult.complete(new MoneyStartupResult(
                    MoneyServiceState.FAILED,
                    null,
                    "MONEY_DISABLED",
                    "Money is disabled by economy.yml"));
            plugin.getLogger().warning(
                    "ShotzokCore Money is disabled by economy.yml; no Money database was opened.");
            return;
        }

        this.config = config;
        this.routingInspector = new MoneyRoutingInspector(
                plugin.getServer(),
                paperCommandProbe);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    /**
     * Called from a monitor-priority COMMANDS lifecycle handler after every
     * plugin has had an opportunity to populate Paper's dispatcher.
     */
    public void onCommandsRegistered(Commands commands) {
        if (config == null || routingInspector == null) {
            return;
        }
        paperCommandProbe.observe(commands);
        commandRoutesObserved = true;
        refreshRouting("Paper command registry rebuilt");
        if (service != null) {
            return;
        }

        this.routingWatchTask = plugin.getServer().getScheduler().runTaskTimer(
                plugin,
                () -> refreshRouting("periodic authority check"),
                100L,
                100L);
        this.service = new SQLiteMoneyService(
                plugin.getDataFolder().toPath(),
                config,
                routingGate,
                plugin.getLogger());
        service.setBankTaxPeriodDays(bankTaxPeriodDays);
        service.start().whenComplete((result, throwable) -> {
            if (throwable != null) {
                startupResult.complete(new MoneyStartupResult(
                        MoneyServiceState.FAILED,
                        null,
                        "STARTUP_WORKER_FAILURE",
                        "Money startup failed with an unexpected worker failure"));
                plugin.getLogger().log(
                        Level.SEVERE,
                        "Money startup failed closed with an unexpected worker failure.",
                        throwable);
                return;
            }
            if (result == null) {
                startupResult.complete(new MoneyStartupResult(
                        MoneyServiceState.FAILED,
                        null,
                        "STARTUP_RESULT_MISSING",
                        "Money startup returned no result"));
                plugin.getLogger().severe(
                        "Money startup failed closed because no result was returned.");
                return;
            }
            startupResult.complete(result);
            if (result.state() == MoneyServiceState.READY) {
                plugin.getLogger().info(
                        "Money ledger initialized and is authoritative at data/economy/money.db.");
            } else if (result.state() == MoneyServiceState.ROUTING_CONFLICT) {
                plugin.getLogger().warning(
                        "Money ledger storage initialized, but all Money access remains blocked "
                                + "by the external authority guard.");
            } else {
                plugin.getLogger().severe(
                        "Money startup failed closed [" + result.failureCode() + "]: "
                                + safeText(result.diagnostic()));
            }
        });
    }

    public void onDisable() {
        startupResult.complete(new MoneyStartupResult(
                MoneyServiceState.CLOSED,
                null,
                "MODULE_CLOSING",
                "Money module closed before startup completed"));
        if (routingWatchTask != null) {
            routingWatchTask.cancel();
            routingWatchTask = null;
        }
        HandlerList.unregisterAll(this);
        if (service == null) {
            return;
        }

        MoneyShutdownReport report = service.shutdown();
        if (report.finalState() == MoneyServiceState.CLOSED && !report.timedOut()) {
            plugin.getLogger().info(
                    "Money ledger closed cleanly after completing "
                            + report.completedOperations() + " accepted database operations.");
        } else {
            plugin.getLogger().severe(
                    "Money ledger shutdown failed closed [" + safeText(report.failureCode())
                            + "]; final state=" + report.finalState()
                            + ", accepted=" + report.acceptedOperations()
                            + ", completed=" + report.completedOperations()
                            + ", rejected=" + report.rejectedOperations() + ".");
        }
    }

    public Optional<MoneyService> service() {
        return Optional.ofNullable(service);
    }

    /**
     * Primes the bank-tax collection period before the Money database starts, so a
     * posting made before the Bank module enables already collects on the right boundary.
     */
    public void setBankTaxPeriodDays(int periodDays) {
        com.shotzok.economy.bank.BankTaxAccrual.periodMillis(periodDays);
        bankTaxPeriodDays = periodDays;
        SQLiteMoneyService current = service;
        if (current != null) {
            current.setBankTaxPeriodDays(periodDays);
        }
    }

    public Optional<com.shotzok.economy.bank.BankPersistenceService> bankPersistence() {
        return Optional.ofNullable(service);
    }

    /**
     * Completes exactly once after the command registry authority check and
     * Money database startup have reached a terminal state.
     */
    public CompletableFuture<MoneyStartupResult> startupResult() {
        return startupResult.thenApply(result -> result);
    }

    public Optional<SellPersistenceService> sellPersistence() {
        return Optional.ofNullable(service);
    }

    public Optional<AuctionPersistenceService> auctionPersistence() {
        return Optional.ofNullable(service);
    }

    public Optional<com.shotzok.bounty.BountyPersistenceService> bountyPersistence() {
        return Optional.ofNullable(service);
    }

    public Optional<MoneyOperatorService> moneyOperations() {
        return Optional.ofNullable(service);
    }

    /** Read-only ledger aggregates for staff analytics; never writes to money.db. */
    public Optional<MoneyAnalyticsService> analytics() {
        return Optional.ofNullable(service);
    }

    public Optional<AuctionOperatorService> auctionOperations() {
        return Optional.ofNullable(service);
    }

    public Optional<MoneyConfig> config() {
        return Optional.ofNullable(config);
    }

    public MoneyRoutingReport routingReport() {
        return routingGate.report();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPluginEnable(PluginEnableEvent event) {
        refreshRouting("plugin enabled: " + event.getPlugin().getName());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPluginDisable(PluginDisableEvent event) {
        refreshRouting("plugin disabled: " + event.getPlugin().getName());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onServiceRegister(ServiceRegisterEvent event) {
        if (isAuthorityService(event.getProvider())) {
            refreshRouting("economy service registered");
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onServiceUnregister(ServiceUnregisterEvent event) {
        if (isAuthorityService(event.getProvider())) {
            refreshRouting("economy service unregistered");
        }
    }

    private void refreshRouting(String trigger) {
        if (routingInspector == null || !commandRoutesObserved) {
            return;
        }
        if (!plugin.getServer().isPrimaryThread()) {
            MoneyRoutingReport indeterminate = new MoneyRoutingReport(
                    MoneyRoutingStatus.INDETERMINATE,
                    Instant.now(),
                    List.of("A relevant external economy registry changed off the Paper main thread."),
                    List.of("Perform a full server restart so Money authority can be revalidated."));
            routingGate.update(indeterminate);
            if (service != null) {
                service.routingChanged();
            }
            logRoutingIfChanged(trigger);
            return;
        }

        routingGate.update(inspectRoutingFailClosed(routingInspector::inspect));
        if (service != null) {
            service.routingChanged();
        }
        logRoutingIfChanged(trigger);
    }

    static MoneyRoutingReport inspectRoutingFailClosed(
            Supplier<MoneyRoutingReport> inspection
    ) {
        try {
            MoneyRoutingReport report = inspection.get();
            if (report == null) {
                throw new IllegalStateException("Routing inspector returned no report.");
            }
            return report;
        } catch (RuntimeException | LinkageError exception) {
            return new MoneyRoutingReport(
                    MoneyRoutingStatus.INDETERMINATE,
                    Instant.now(),
                    List.of("Money authority inspection failed unexpectedly ("
                            + exception.getClass().getSimpleName() + ")."),
                    List.of(
                            "Treat all Money routes as unavailable.",
                            "Resolve the external economy inspection failure and restart the server."));
        }
    }

    private boolean isAuthorityService(RegisteredServiceProvider<?> provider) {
        String serviceName = provider.getService().getName();
        return serviceName.equals(EXCELLENT_ECONOMY_API)
                || serviceName.equals(VAULT_ECONOMY)
                || serviceName.equals(VAULT2_ECONOMY);
    }

    private void logRoutingIfChanged(String trigger) {
        MoneyRoutingReport report = routingGate.report();
        if (report.status() == lastLoggedStatus && report.findings().equals(lastLoggedFindings)) {
            return;
        }
        lastLoggedStatus = report.status();
        lastLoggedFindings = report.findings();
        if (report.safe()) {
            plugin.getLogger().info("Money authority check passed (" + safeText(trigger) + ").");
            return;
        }
        plugin.getLogger().warning(
                "Money authority check blocked all Money access (" + safeText(trigger)
                        + "): " + String.join(" ", report.findings()));
        for (String action : report.requiredActions()) {
            plugin.getLogger().warning("Money remediation: " + safeText(action));
        }
    }

    private String safeText(String text) {
        if (text == null || text.isBlank()) {
            return "unspecified";
        }
        String safe = text.replaceAll("[\\r\\n\\t]", " ");
        return safe.length() > 320 ? safe.substring(0, 320) : safe;
    }
}
