package com.shotzok.economy.money.routing;

import java.io.File;
import java.lang.reflect.Array;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.bukkit.Server;
import org.bukkit.command.Command;
import org.bukkit.command.PluginIdentifiableCommand;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;

/**
 * Reads Bukkit's live command/service registries and ExcellentEconomy's live
 * currency registry. This class must only be called from the Paper main thread.
 */
public final class MoneyRoutingInspector {
    private static final String EXCELLENT_ECONOMY_PLUGIN = "ExcellentEconomy";
    private static final String EXCELLENT_ECONOMY_API =
            "su.nightexpress.excellenteconomy.api.ExcellentEconomyAPI";
    private static final Set<String> VAULT_ECONOMY_SERVICES = Set.of(
            "net.milkbowl.vault.economy.Economy",
            "net.milkbowl.vault2.economy.Economy");

    private final Server server;
    private final Clock clock;
    private final PaperMoneyCommandRouteProbe paperCommandProbe;
    private final ExcellentEconomyVaultSettings vaultSettings;

    public MoneyRoutingInspector(Server server, PaperMoneyCommandRouteProbe paperCommandProbe) {
        this(server, paperCommandProbe, Clock.systemUTC());
    }

    MoneyRoutingInspector(
            Server server,
            PaperMoneyCommandRouteProbe paperCommandProbe,
            Clock clock
    ) {
        this.server = Objects.requireNonNull(server, "server");
        this.paperCommandProbe = Objects.requireNonNull(paperCommandProbe, "paperCommandProbe");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.vaultSettings = new ExcellentEconomyVaultSettings(clock, this::safeFailure);
    }

    public MoneyRoutingReport inspect() {
        if (!server.isPrimaryThread()) {
            return indeterminate("Money routing inspection was requested off the Paper main thread.");
        }

        List<String> failures = new ArrayList<>();
        Set<String> currencyIds = new LinkedHashSet<>();
        Set<String> columnNames = new LinkedHashSet<>();
        Set<String> commandAliases = new LinkedHashSet<>();
        List<String> boundaryViolations = new ArrayList<>();
        boolean excellentEconomyActive = false;
        boolean apiInspected = false;
        boolean vaultEnabled = false;
        String vaultCurrency = "";

        Plugin excellentEconomy = server.getPluginManager().getPlugin(EXCELLENT_ECONOMY_PLUGIN);
        if (excellentEconomy != null && excellentEconomy.isEnabled()) {
            excellentEconomyActive = true;
            apiInspected = inspectExcellentEconomyApi(
                    excellentEconomy,
                    currencyIds,
                    columnNames,
                    commandAliases,
                    boundaryViolations,
                    failures);
            ExcellentEconomyVaultSettings.Settings vaultConfiguration =
                    inspectExcellentEconomyVaultConfiguration(excellentEconomy, failures);
            vaultEnabled = vaultConfiguration.enabled();
            vaultCurrency = vaultConfiguration.currency();
        }

        List<String> vaultProviders = inspectVaultProviders(failures);
        String moneyCommandOwner = inspectMoneyCommandOwner(failures);
        ExternalEconomySnapshot snapshot = new ExternalEconomySnapshot(
                excellentEconomyActive,
                apiInspected,
                currencyIds,
                columnNames,
                commandAliases,
                boundaryViolations,
                vaultEnabled,
                vaultCurrency,
                !vaultProviders.isEmpty(),
                String.join(",", vaultProviders),
                moneyCommandOwner,
                failures);
        return MoneyRoutingPolicy.evaluate(
                snapshot,
                Instant.ofEpochMilli(Math.max(0L, clock.millis())));
    }

    private boolean inspectExcellentEconomyApi(
            Plugin excellentEconomy,
            Set<String> currencyIds,
            Set<String> columnNames,
            Set<String> commandAliases,
            List<String> boundaryViolations,
            List<String> failures
    ) {
        RegisteredServiceProvider<?> registration = server.getServicesManager()
                .getRegistrations(excellentEconomy)
                .stream()
                .filter(candidate -> candidate.getService().getName().equals(EXCELLENT_ECONOMY_API))
                .findFirst()
                .orElse(null);
        if (registration == null || registration.getProvider() == null) {
            failures.add("ExcellentEconomy's registered API provider is unavailable.");
            return false;
        }

        try {
            Object provider = registration.getProvider();
            Object currencies = provider.getClass().getMethod("getCurrencies").invoke(provider);
            if (!(currencies instanceof Iterable<?> iterable)) {
                failures.add("ExcellentEconomy's currency registry returned an unexpected value.");
                return false;
            }
            for (Object currency : iterable) {
                if (currency == null) {
                    failures.add("ExcellentEconomy's currency registry contained a null entry.");
                    return false;
                }
                String id = invokeString(currency, "getId");
                String column = invokeString(currency, "getColumnName");
                Set<String> aliases = new LinkedHashSet<>();
                addAliases(aliases, currency.getClass().getMethod("getCommandAliases").invoke(currency));
                currencyIds.add(id);
                columnNames.add(column);
                commandAliases.addAll(aliases);
                if (id.equalsIgnoreCase("keys")) {
                    validateKeysBoundary(currency, column, aliases, boundaryViolations);
                }
            }
            return true;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException exception) {
            failures.add("ExcellentEconomy's live currency API could not be read: " + safeFailure(exception));
            return false;
        }
    }

    private ExcellentEconomyVaultSettings.Settings inspectExcellentEconomyVaultConfiguration(
            Plugin excellentEconomy,
            List<String> failures
    ) {
        // Parsed only when the file changed; see ExcellentEconomyVaultSettings.
        return vaultSettings.read(new File(excellentEconomy.getDataFolder(), "config.yml"), failures);
    }

    private List<String> inspectVaultProviders(List<String> failures) {
        Set<String> providers = new LinkedHashSet<>();
        try {
            for (Plugin plugin : server.getPluginManager().getPlugins()) {
                Collection<RegisteredServiceProvider<?>> registrations =
                        server.getServicesManager().getRegistrations(plugin);
                for (RegisteredServiceProvider<?> registration : registrations) {
                    if (VAULT_ECONOMY_SERVICES.contains(registration.getService().getName())) {
                        providers.add(safeLabel(plugin.getName()) + ":"
                                + safeLabel(registration.getProvider().getClass().getName()));
                    }
                }
            }
        } catch (RuntimeException exception) {
            failures.add("Bukkit's Vault Economy service registry could not be read: "
                    + safeFailure(exception));
        }
        return List.copyOf(providers);
    }

    private String inspectMoneyCommandOwner(List<String> failures) {
        Set<String> owners = new LinkedHashSet<>();
        try {
            Command command = server.getCommandMap().getCommand("money");
            if (command != null) {
                if (command instanceof PluginIdentifiableCommand identifiable) {
                    owners.add(identifiable.getPlugin().getName());
                } else {
                    owners.add("unresolved:" + command.getClass().getSimpleName());
                }
            }
        } catch (RuntimeException exception) {
            failures.add("Bukkit's /money command route could not be inspected: "
                    + safeFailure(exception));
        }

        PaperMoneyCommandRouteProbe.ProbeResult paper = paperCommandProbe.inspect();
        if (!paper.inspected()) {
            failures.add("Paper's Brigadier command route could not be inspected: "
                    + safeLabel(paper.failure()));
        } else if (paper.moneyCommandRegistered()) {
            owners.add(paper.shotzokCoreNamespacedRouteRegistered()
                    ? "ShotzokCore"
                    : "unresolved:Paper-Brigadier");
        }
        for (String externalRoute : paper.externalNamespacedRoutes()) {
            owners.add("Paper-Brigadier:" + externalRoute);
        }
        return String.join(",", owners);
    }

    private MoneyRoutingReport indeterminate(String failure) {
        return MoneyRoutingPolicy.evaluate(
                new ExternalEconomySnapshot(
                        false,
                        false,
                        Set.of(),
                        Set.of(),
                        Set.of(),
                        List.of(),
                        false,
                        "",
                        false,
                        "",
                        "",
                        List.of(failure)),
                Instant.ofEpochMilli(Math.max(0L, clock.millis())));
    }

    private String invokeString(Object target, String methodName)
            throws NoSuchMethodException, InvocationTargetException, IllegalAccessException {
        Method method = target.getClass().getMethod(methodName);
        Object value = method.invoke(target);
        if (!(value instanceof String string) || string.isBlank()) {
            throw new IllegalStateException(methodName + " returned a blank or non-text value");
        }
        return string.trim();
    }

    private void addAliases(Set<String> aliases, Object rawAliases) {
        if (rawAliases instanceof String[] values) {
            for (String value : values) {
                addAlias(aliases, value);
            }
            return;
        }
        if (rawAliases != null && rawAliases.getClass().isArray()) {
            for (int index = 0; index < Array.getLength(rawAliases); index++) {
                Object value = Array.get(rawAliases, index);
                if (!(value instanceof String string)) {
                    throw new IllegalStateException("getCommandAliases returned a non-text alias");
                }
                addAlias(aliases, string);
            }
            return;
        }
        throw new IllegalStateException("getCommandAliases returned a non-array value");
    }

    private void addAlias(Set<String> aliases, String alias) {
        if (alias == null || alias.isBlank()) {
            throw new IllegalStateException("getCommandAliases returned a blank alias");
        }
        aliases.add(alias.trim());
    }

    private void validateKeysBoundary(
            Object currency,
            String column,
            Set<String> aliases,
            List<String> violations
    ) throws ReflectiveOperationException {
        String name = invokeString(currency, "getName");
        String prefix = invokeString(currency, "getPrefix");
        String symbol = invokeString(currency, "getSymbol");
        violations.addAll(keysBoundaryViolations(name, prefix, symbol, column, aliases));
    }

    static List<String> keysBoundaryViolations(
            String name,
            String prefix,
            String symbol,
            String column,
            Set<String> aliases
    ) {
        List<String> violations = new ArrayList<>();
        if (!column.equalsIgnoreCase("keys")) {
            violations.add("ExcellentEconomy's keys currency must use the keys database column.");
        }
        if (aliases.size() != 1 || aliases.stream().noneMatch("keys"::equalsIgnoreCase)) {
            violations.add("ExcellentEconomy's keys currency must expose only the keys command alias.");
        }
        if (!name.equalsIgnoreCase("keys") || !prefix.equalsIgnoreCase("keys")) {
            violations.add("ExcellentEconomy's keys currency must retain the Keys name and prefix.");
        }
        String presentation = (name + " " + prefix + " " + symbol).toLowerCase(java.util.Locale.ROOT);
        if (presentation.contains("\uFF04")
                || presentation.contains("\uFE69")
                || presentation.contains("$")
                || presentation.contains("money")
                || presentation.contains("cash")
                || presentation.contains("dollar")
                || presentation.contains("usd")) {
            violations.add("ExcellentEconomy's keys currency cannot use Money or dollar presentation.");
        }
        return List.copyOf(violations);
    }

    private String safeFailure(Throwable throwable) {
        Throwable source = throwable instanceof InvocationTargetException invocation
                && invocation.getCause() != null
                ? invocation.getCause()
                : throwable;
        String message = source.getMessage();
        if (message == null || message.isBlank()) {
            return source.getClass().getSimpleName();
        }
        return safeLabel(message);
    }

    private String safeLabel(String value) {
        String safe = value == null ? "" : value.replaceAll("[^A-Za-z0-9_.:$ -]", "?");
        return safe.length() > 160 ? safe.substring(0, 160) : safe;
    }
}
