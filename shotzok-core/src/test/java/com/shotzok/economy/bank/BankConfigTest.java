package com.shotzok.economy.bank;

import com.shotzok.core.StrictYamlConfigLoader;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import java.io.IOException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class BankConfigTest {
    @Test void cashThresholdHasLegacyDefaultAndRejectsMalformedOrNegativeValues() throws Exception {
        var yaml = defaults(); yaml.set("cash.sell-payout-threshold", null);
        assertEquals(100_000, BankConfig.read(yaml).sellPayoutThreshold());
        yaml.set("cash.sell-payout-threshold", "2000.50");
        assertEquals(200_050, BankConfig.read(yaml).sellPayoutThreshold());
        for (Object value : new Object[]{"-1.00", "1e3", 1000, "broken"}) {
            yaml.set("cash.sell-payout-threshold", value);
            assertThrows(IOException.class, () -> BankConfig.read(yaml));
        }
    }
    @Test void cashGlintDefaultsOnForExistingOwnerFilesAndValidatesOverrides() throws Exception {
        var yaml = defaults();
        assertTrue(BankConfig.read(yaml).cashGlint());
        yaml.set("cash.glint", null);
        assertTrue(BankConfig.read(yaml).cashGlint());
        yaml.set("cash.glint", false);
        assertFalse(BankConfig.read(yaml).cashGlint());
        yaml.set("cash.glint", "false");
        assertThrows(IOException.class, () -> BankConfig.read(yaml));
    }
    @BeforeAll static void registry() { PaperRegistryTestBootstrap.install(); }
    static YamlConfiguration defaults() throws Exception {
        try (var input = BankConfigTest.class.getResourceAsStream("/bank.yml")) {
            return StrictYamlConfigLoader.parse("bank test", new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)).yaml();
        }
    }
    @Test void defaultsMatchAgreedEconomyAndCompactMenu() throws Exception {
        var config = BankConfig.read(defaults());
        assertEquals(500, config.taxBasisPoints()); assertEquals(100_000, config.denomination());
        assertEquals(100_000_000, config.enderLimit()); assertEquals(64, config.maximumBills());
        assertEquals(13, config.buttons().get("balance").slot()); assertEquals(13, config.buttons().get("amount").slot());
        assertEquals(300, config.yaml().getInt("cash.drop-delay-millis"));
        assertEquals("&8ʙᴀɴᴋ", config.text("gui.title"));
    }
    @Test void slotMinusOneHidesAButtonOrStepWithoutCountingAsAnOverlap() throws Exception {
        var yaml = defaults();
        yaml.set("gui.shop-funding.slot", -1); yaml.set("gui.auction-funding.slot", -1); yaml.set("gui.balance.slot", -1);
        yaml.set("gui.steps.8.plus-slot", -1);
        var config = BankConfig.read(yaml);
        assertEquals(BankConfig.HIDDEN, config.buttons().get("shop-funding").slot());
        assertEquals(BankConfig.HIDDEN, config.buttons().get("auction-funding").slot(), "two hidden buttons do not overlap");
        assertTrue(config.steps().stream().anyMatch(step -> step.amount() == 8 && step.plusSlot() == BankConfig.HIDDEN));
        var below = defaults(); below.set("gui.deposit.slot", -2); assertThrows(IOException.class, () -> BankConfig.read(below));
        var outside = defaults(); outside.set("gui.deposit.slot", 27); assertThrows(IOException.class, () -> BankConfig.read(outside));
    }
    @Test void invalidRatesOverlappingSlotsAndRemovedRequiredValuesRejectCandidate() throws Exception {
        var yaml = defaults(); yaml.set("tax.daily-percent", "-1"); assertThrows(IOException.class, () -> BankConfig.read(yaml));
        var slots = defaults(); slots.set("gui.withdraw.slot", 13); assertThrows(IOException.class, () -> BankConfig.read(slots));
        var deleted = defaults(); deleted.set("cash.name", null); assertThrows(IOException.class, () -> BankConfig.read(deleted));
        var step = defaults(); step.set("gui.steps.8.plus-slot", 13); assertThrows(IOException.class, () -> BankConfig.read(step));
        var color = defaults(); color.set("webhook.embed.colors.OPEN", "red"); assertThrows(IOException.class, () -> BankConfig.read(color));
    }
    @Test void periodicTaxReadsPercentPerPeriodAndKeepsTheDailyFormAsDefault() throws Exception {
        var config = BankConfig.read(defaults());
        assertEquals(1, config.taxPeriodDays());
        var periodic = defaults(); periodic.set("tax.period-hours", 48); periodic.set("tax.period-percent", "3.00");
        var read = BankConfig.read(periodic);
        assertEquals(150, read.taxBasisPoints()); assertEquals(2, read.taxPeriodDays());
        var hours = defaults(); hours.set("tax.period-hours", 36); hours.set("tax.period-percent", "3.00");
        assertThrows(IOException.class, () -> BankConfig.read(hours));
        var uneven = defaults(); uneven.set("tax.period-hours", 72); uneven.set("tax.period-percent", "1.00");
        assertThrows(IOException.class, () -> BankConfig.read(uneven));
        var missing = defaults(); missing.set("tax.period-hours", 48);
        assertThrows(IOException.class, () -> BankConfig.read(missing));
        var tooLong = defaults(); tooLong.set("tax.period-hours", 744); tooLong.set("tax.period-percent", "31.00");
        assertThrows(IOException.class, () -> BankConfig.read(tooLong));
    }
    @Test void balanceLimitBusyAndRetryHaveTheirOwnMessagesWithCodeDefaults() throws Exception {
        var config = BankConfig.read(defaults());
        assertTrue(config.messages().get("balance-limit").text().contains("maximum"));
        assertTrue(config.messages().get("retry").text().contains("try again"));
        var owner = defaults(); owner.set("messages.balance-limit", "&cToo rich");
        assertEquals("&cToo rich", BankConfig.read(owner).messages().get("balance-limit").text());
        java.util.Map<String, String> expected = java.util.Map.of(
                "PLAYER_BALANCE_LIMIT", "balance-limit", "BALANCE_LIMIT_EXCEEDED", "balance-limit",
                "BUSY", "busy", "SERIAL_CONFLICT", "retry", "CASH_FROZEN", "cash-frozen",
                "BANK_TAX_RESERVED", "tax-reserved", "INSUFFICIENT_FUNDS", "insufficient-funds",
                "INVALID_CASH", "invalid-cash");
        expected.forEach((code, key) -> {
            assertEquals(key, CashTransfers.rejection(new CashResult(CashResult.State.REJECTED, code)), code);
            assertNotNull(config.messages().get(key), key);
        });
    }
    @Test void invalidAndFrozenCashUseTheSameRedActionBar() throws Exception {
        var config = BankConfig.read(defaults());
        for (String key : java.util.List.of("invalid-cash", "cash-frozen")) {
            var message = config.messages().get(key);
            assertEquals(com.shotzok.core.message.MessageDelivery.ACTION_BAR, message.delivery());
            assertEquals("&cThis cash is invalid", message.text());
        }
    }
    @Test void disabledMessageRemainsDisabledAndEmptyLoreIsPreserved() throws Exception {
        var yaml = defaults(); yaml.set("messages.success.text", ""); yaml.set("gui.deposit.lore", java.util.List.of());
        var config = BankConfig.read(yaml); assertFalse(config.messages().get("success").sendsPacket()); assertTrue(config.buttons().get("deposit").lore().isEmpty());
    }
    @Test void optionalTaxMessageHonorsOwnerTextAndDisablementWithoutRewritingOlderConfigs() throws Exception {
        var yaml = defaults(); yaml.set("messages.tax-reserved", null);
        var legacy = BankConfig.read(yaml);
        assertEquals(legacy.messages().get("insufficient-funds"), legacy.messages().get("tax-reserved"));
        assertFalse(yaml.contains("messages.tax-reserved"));
        yaml.set("messages.tax-reserved.text", "Reserved %tax%, available %available%");
        yaml.set("messages.tax-reserved.delivery", "DISABLED");
        assertFalse(BankConfig.read(yaml).messages().get("tax-reserved").sendsPacket());
        yaml.set("messages.tax-reserved.delivery", "TYPO");
        assertThrows(IOException.class, () -> BankConfig.read(yaml));
    }
}
