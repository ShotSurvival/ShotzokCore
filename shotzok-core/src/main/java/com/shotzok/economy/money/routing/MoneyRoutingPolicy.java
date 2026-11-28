package com.shotzok.economy.money.routing;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public final class MoneyRoutingPolicy {
    private static final List<String> REMEDIATION = List.of(
            "Stop the server and make a verified backup of the complete plugins/ExcellentEconomy folder.",
            "Archive currencies/money.yml and every other non-keys currency file outside ExcellentEconomy's active currencies directory; do not delete or import stored balances.",
            "Set ExcellentEconomy Integration.Vault.Enabled to false while preserving the keys currency unchanged.",
            "Remove every external /money and Vault Economy route, leaving only ShotzokCore's route, then perform a full server restart.");

    private MoneyRoutingPolicy() {
    }

    public static MoneyRoutingReport evaluate(ExternalEconomySnapshot snapshot, Instant checkedAt) {
        List<String> findings = new ArrayList<>();
        if (!snapshot.inspectionFailures().isEmpty()) {
            snapshot.inspectionFailures().forEach(failure ->
                    findings.add("External economy inspection was inconclusive: " + failure));
        }

        if (snapshot.excellentEconomyActive()) {
            if (!snapshot.excellentEconomyApiInspected()) {
                findings.add("ExcellentEconomy is active but its currency registry could not be conclusively inspected.");
            }
            if (snapshot.excellentEconomyCurrencyIds().size() != 1
                    || snapshot.excellentEconomyCurrencyIds().stream()
                    .noneMatch("keys"::equalsIgnoreCase)) {
                findings.add("ExcellentEconomy must expose exactly one active currency with ID keys.");
            }
            findings.addAll(snapshot.excellentEconomyBoundaryViolations());
            if (containsMoney(snapshot.excellentEconomyCurrencyIds())) {
                findings.add("ExcellentEconomy exposes an active currency ID named money.");
            }
            String nonKeyCurrencies = snapshot.excellentEconomyCurrencyIds().stream()
                    .filter(value -> !"keys".equalsIgnoreCase(value))
                    .sorted(String.CASE_INSENSITIVE_ORDER)
                    .collect(java.util.stream.Collectors.joining(","));
            if (!nonKeyCurrencies.isEmpty()) {
                findings.add("ExcellentEconomy exposes non-keys currencies even though it is reserved "
                        + "for the keys ledger: " + safeLabel(nonKeyCurrencies) + ".");
            }
            if (containsMoney(snapshot.excellentEconomyColumnNames())) {
                findings.add("ExcellentEconomy has an active currency backed by the money column.");
            }
            if (containsMoney(snapshot.excellentEconomyCommandAliases())) {
                findings.add("ExcellentEconomy exposes the /money currency command alias.");
            }
            if (snapshot.excellentEconomyVaultEnabled()) {
                findings.add("ExcellentEconomy Vault integration is enabled for currency '"
                        + safeLabel(snapshot.excellentEconomyVaultCurrency()) + "'.");
            }
        }

        if (snapshot.externalVaultProviderActive()) {
            findings.add("An external Vault Economy provider is active: "
                    + safeLabel(snapshot.externalVaultProvider()) + ".");
        }
        if (!snapshot.moneyCommandOwner().isBlank()
                && java.util.Arrays.stream(snapshot.moneyCommandOwner().split(","))
                .anyMatch(owner -> !owner.equalsIgnoreCase("ShotzokCore"))) {
            findings.add("The /money command is owned by external provider "
                    + safeLabel(snapshot.moneyCommandOwner()) + ".");
        }

        if (findings.isEmpty()) {
            return new MoneyRoutingReport(MoneyRoutingStatus.SAFE, checkedAt, List.of(), List.of());
        }
        MoneyRoutingStatus status = snapshot.inspectionFailures().isEmpty()
                ? MoneyRoutingStatus.CONFLICT
                : MoneyRoutingStatus.INDETERMINATE;
        return new MoneyRoutingReport(status, checkedAt, findings, REMEDIATION);
    }

    private static boolean containsMoney(Set<String> values) {
        return values.stream().map(value -> value.toLowerCase(Locale.ROOT)).anyMatch("money"::equals);
    }

    private static String safeLabel(String value) {
        if (value == null || value.isBlank()) {
            return "unknown";
        }
        String safe = value.replaceAll("[^A-Za-z0-9_.:$-]", "?");
        return safe.length() > 96 ? safe.substring(0, 96) : safe;
    }
}
