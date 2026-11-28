package com.shotzok.economy.money.routing;

import java.util.List;
import java.util.Set;

public record ExternalEconomySnapshot(
        boolean excellentEconomyActive,
        boolean excellentEconomyApiInspected,
        Set<String> excellentEconomyCurrencyIds,
        Set<String> excellentEconomyColumnNames,
        Set<String> excellentEconomyCommandAliases,
        List<String> excellentEconomyBoundaryViolations,
        boolean excellentEconomyVaultEnabled,
        String excellentEconomyVaultCurrency,
        boolean externalVaultProviderActive,
        String externalVaultProvider,
        String moneyCommandOwner,
        List<String> inspectionFailures
) {
    public ExternalEconomySnapshot {
        excellentEconomyCurrencyIds = Set.copyOf(excellentEconomyCurrencyIds);
        excellentEconomyColumnNames = Set.copyOf(excellentEconomyColumnNames);
        excellentEconomyCommandAliases = Set.copyOf(excellentEconomyCommandAliases);
        excellentEconomyBoundaryViolations = List.copyOf(excellentEconomyBoundaryViolations);
        excellentEconomyVaultCurrency = excellentEconomyVaultCurrency == null ? "" : excellentEconomyVaultCurrency;
        externalVaultProvider = externalVaultProvider == null ? "" : externalVaultProvider;
        moneyCommandOwner = moneyCommandOwner == null ? "" : moneyCommandOwner;
        inspectionFailures = List.copyOf(inspectionFailures);
    }
}
