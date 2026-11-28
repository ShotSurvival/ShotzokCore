package com.shotzok.economy.money.routing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class MoneyRoutingPolicyTest {
    private static final Instant CHECKED_AT = Instant.parse("2026-07-30T00:00:00Z");

    @Test
    void keysOnlyExcellentEconomyWithoutVaultOrMoneyAliasIsSafe() {
        MoneyRoutingReport report = MoneyRoutingPolicy.evaluate(snapshot(
                true,
                true,
                Set.of("keys"),
                Set.of("keys"),
                Set.of("keys"),
                false,
                "",
                false,
                "",
                "",
                List.of()), CHECKED_AT);

        assertTrue(report.safe());
        assertEquals(MoneyRoutingStatus.SAFE, report.status());
        assertTrue(report.findings().isEmpty());
    }

    @Test
    void shotzokCoreMayOwnMoneyButMixedOwnershipFailsClosed() {
        ExternalEconomySnapshot safe = snapshot(
                false, true, Set.of(), Set.of(), Set.of(),
                false, "", false, "", "ShotzokCore", List.of());
        ExternalEconomySnapshot conflict = snapshot(
                false, true, Set.of(), Set.of(), Set.of(),
                false, "", false, "",
                "ShotzokCore,Paper-Brigadier:otherplugin:money", List.of());

        assertTrue(MoneyRoutingPolicy.evaluate(safe, CHECKED_AT).safe());
        assertFalse(MoneyRoutingPolicy.evaluate(conflict, CHECKED_AT).safe());
    }

    @Test
    void everyIndependentExternalMoneyRouteBlocksAuthority() {
        List<ExternalEconomySnapshot> conflicts = List.of(
                snapshot(true, true, Set.of("MoNeY"), Set.of(), Set.of(),
                        false, "", false, "", "", List.of()),
                snapshot(true, true, Set.of("keys"), Set.of("money"), Set.of(),
                        false, "", false, "", "", List.of()),
                snapshot(true, true, Set.of("keys"), Set.of("keys"), Set.of("MONEY"),
                        false, "", false, "", "", List.of()),
                snapshot(true, true, Set.of("keys", "coins"), Set.of("keys", "coins"), Set.of("keys", "coins"),
                        false, "", false, "", "", List.of()),
                snapshot(true, true, Set.of("keys"), Set.of("keys"), Set.of("keys"),
                        true, "money", false, "", "", List.of()),
                snapshot(false, true, Set.of(), Set.of(), Set.of(),
                        false, "", true, "ExcellentEconomy", "", List.of()),
                snapshot(false, true, Set.of(), Set.of(), Set.of(),
                        false, "", false, "", "SomeOtherPlugin", List.of()));

        for (ExternalEconomySnapshot conflict : conflicts) {
            MoneyRoutingReport report = MoneyRoutingPolicy.evaluate(conflict, CHECKED_AT);
            assertFalse(report.safe());
            assertEquals(MoneyRoutingStatus.CONFLICT, report.status());
            assertFalse(report.findings().isEmpty());
            assertFalse(report.requiredActions().isEmpty());
        }
    }

    @Test
    void inconclusiveInspectionFailsClosedAndSanitizesProviderLabels() {
        ExternalEconomySnapshot snapshot = snapshot(
                true,
                false,
                Set.of(),
                Set.of(),
                Set.of(),
                false,
                "",
                true,
                "bad\nprovider",
                "",
                List.of("reflection failed"));

        MoneyRoutingReport report = MoneyRoutingPolicy.evaluate(snapshot, CHECKED_AT);

        assertEquals(MoneyRoutingStatus.INDETERMINATE, report.status());
        assertFalse(report.safe());
        assertTrue(report.findings().stream().anyMatch(value -> value.contains("inconclusive")));
        assertTrue(report.findings().stream().noneMatch(value -> value.contains("\n")));
    }

    private ExternalEconomySnapshot snapshot(
            boolean excellentActive,
            boolean apiInspected,
            Set<String> currencyIds,
            Set<String> columns,
            Set<String> aliases,
            boolean excellentVaultEnabled,
            String excellentVaultCurrency,
            boolean vaultProvider,
            String vaultProviderName,
            String moneyCommandOwner,
            List<String> failures
    ) {
        return new ExternalEconomySnapshot(
                excellentActive,
                apiInspected,
                currencyIds,
                columns,
                aliases,
                List.of(),
                excellentVaultEnabled,
                excellentVaultCurrency,
                vaultProvider,
                vaultProviderName,
                moneyCommandOwner,
                failures);
    }
}
