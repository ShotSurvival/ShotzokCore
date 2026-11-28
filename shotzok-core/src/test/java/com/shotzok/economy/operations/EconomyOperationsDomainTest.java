package com.shotzok.economy.operations;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.MoneyMetadata;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

final class EconomyOperationsDomainTest {
    @Test
    void adminDebitsBelowReservedBankTaxAreRefusedAtPreview() {
        MoneyAmount balance = MoneyAmount.parse("100.00");
        // $10 reserved for tax: a result below it is refused, at or above it is fine.
        assertTrue(EconomyOperationsModule.dipsIntoReservedTax(balance, MoneyAmount.parse("9.99"), 1_000));
        assertTrue(EconomyOperationsModule.dipsIntoReservedTax(balance, MoneyAmount.ZERO, 1_000));
        assertFalse(EconomyOperationsModule.dipsIntoReservedTax(balance, MoneyAmount.parse("10.00"), 1_000));
        assertFalse(EconomyOperationsModule.dipsIntoReservedTax(balance, MoneyAmount.parse("50.00"), 1_000));
        // Credits and accounts without reserved tax are never refused for tax.
        assertFalse(EconomyOperationsModule.dipsIntoReservedTax(MoneyAmount.ZERO, MoneyAmount.parse("5.00"), 1_000));
        assertFalse(EconomyOperationsModule.dipsIntoReservedTax(balance, MoneyAmount.ZERO, 0));
        assertTrue(EconomyOperationsConfigLoader.CODE_DEFAULT_MESSAGES.get("money-tax-reserved")
                .contains("next tax collection"));
    }

    @Test
    void bundledConfigUsesNarrowOpOnlyPermissionIdentities() throws Exception {
        try (var stream = getClass().getClassLoader()
                .getResourceAsStream("economy-operations.yml")) {
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(
                    new InputStreamReader(stream, StandardCharsets.UTF_8));
            assertTrue(yaml.getBoolean("enabled"));
            assertEquals("shotzokcore.money.admin.adjust",
                    yaml.getString("permissions.money.adjust"));
            assertEquals("shotzokcore.auction.admin.cancel",
                    yaml.getString("permissions.auction.cancel"));
            assertEquals(45, yaml.getInt("confirmation.timeout-seconds"));
            assertEquals(2, yaml.getInt("config-migrations.admin-help"));
            assertTrue(yaml.getString("messages.money-help-header")
                    .contains("Money Admin"));
            assertTrue(yaml.getString("messages.auction-help-cancel")
                    .contains("/ah admin cancel"));
            assertFalse(yaml.getString("messages.confirmation-preview").contains("%uuid%"));
            assertTrue(yaml.getString("messages.confirmation-confirm-button")
                    .contains("CONFIRM"));
        }
    }

    @Test
    void adjustmentPayloadRejectsMismatchedDeltaAndTarget() {
        UUID player = UUID.randomUUID();
        MoneyAccountSnapshot snapshot =
                new MoneyAccountSnapshot(player, MoneyAmount.parse("5.00"), 3, false);
        assertThrows(IllegalArgumentException.class, () -> new MoneyAdminAdjustment(
                UUID.randomUUID(), player, MoneyAdminAdjustment.Operation.ADD,
                MoneyAmount.parse("1.00"), MoneyAmount.parse("2.00"),
                Optional.empty(), MoneyMetadata.empty()));
        assertThrows(IllegalArgumentException.class, () -> new MoneyAdminAdjustment(
                UUID.randomUUID(), UUID.randomUUID(), MoneyAdminAdjustment.Operation.SET,
                MoneyAmount.parse("6.00"), MoneyAmount.parse("1.00"),
                Optional.of(snapshot), MoneyMetadata.empty()));
    }

    @Test
    void moderationAuditRejectsControlCharactersAndFalseConsoleIdentity() {
        assertThrows(IllegalArgumentException.class, () ->
                new AuctionOperatorModels.AdminCancel(
                        UUID.randomUUID(), UUID.randomUUID(), 1,
                        "CONSOLE", "not-console", "CONSOLE", "reason"));
        assertThrows(IllegalArgumentException.class, () ->
                new AuctionOperatorModels.AdminCancel(
                        UUID.randomUUID(), UUID.randomUUID(), 1,
                        "CONSOLE", "console", "CONSOLE", "bad\nreason"));
    }

    @Test
    void moneyHistoryPageIsStrictlyBounded() {
        assertThrows(IllegalArgumentException.class,
                () -> new MoneyHistoryPage(0, 10, false, java.util.List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> new MoneyHistoryPage(1, 51, false, java.util.List.of()));
        assertEquals(Map.of(), MoneyMetadata.empty().asMap());
    }
}
