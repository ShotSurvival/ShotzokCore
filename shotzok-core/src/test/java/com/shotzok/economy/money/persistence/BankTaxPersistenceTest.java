package com.shotzok.economy.money.persistence;

import com.shotzok.economy.bank.*;
import com.shotzok.economy.money.*;
import java.nio.file.Path;
import java.time.*;
import java.util.UUID;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;
import static com.shotzok.economy.money.persistence.MoneyTestFixture.await;

class BankTaxPersistenceTest {
    @TempDir Path root;

    @Test void fiveThousandWithdrawalFromFivePointNineThousandSucceedsWithOrdinaryDailyTax() throws Exception {
        var clock = new MutableClock();
        try (var fixture = MoneyTestFixture.withClock(root, clock)) {
            fixture.start(); var service = fixture.service(); UUID player = UUID.randomUUID();
            await(service.configureBankTax(500));
            await(service.credit(UUID.randomUUID(), player, MoneySystemAccount.ADMIN_ADJUSTMENTS,
                    MoneyAmount.ofCents(590_442), MoneyTransactionReason.ADMIN_ADJUSTMENT, MoneyMetadata.empty()));
            clock.advance(43_200_000);
            var before = await(service.bankSnapshot(player));
            assertEquals(0, before.reservedTaxCents());
            assertEquals(590_442, before.availableCents());
            assertEquals(29_522, before.nextTaxCents());
            var withdraw = withdrawal(player, 5);
            assertTrue(await(service.prepareCash(withdraw)).prepared());
            assertEquals(CashResult.State.COMPLETED, await(service.completeCash(withdraw.operation(), player, withdraw.hash())).state());
            var after = await(service.bankSnapshot(player));
            assertEquals(90_442, after.balanceCents());
            assertEquals(4_522, after.nextTaxCents());
            clock.advance(43_200_000);
            assertEquals(85_920, await(service.bankSnapshot(player)).balanceCents(), "5% of what was left at midnight");
            assertTrue(await(service.reconciliationReport()).healthy());
        }
    }

    @Test void legacyAccruedTaxStaysReservedUntilItsFirstCollectionAfterMostOfTheBalanceWasWithdrawn() throws Exception {
        var clock = new MutableClock();
        try (var fixture = MoneyTestFixture.withClock(root, clock)) {
            fixture.start(); var service = fixture.service(); UUID player = UUID.randomUUID();
            await(service.configureBankTax(500));
            await(service.credit(UUID.randomUUID(), player, MoneySystemAccount.ADMIN_ADJUSTMENTS,
                    MoneyAmount.ofCents(8_390_000), MoneyTransactionReason.ADMIN_ADJUSTMENT, MoneyMetadata.empty()));
            clock.advance(43_200_000);
            var first = withdrawal(player, 78);
            assertTrue(await(service.prepareCash(first)).prepared());
            await(service.completeCash(first.operation(), player, first.hash()));
            assertEquals(0, await(service.bankSnapshot(player)).reservedTaxCents());
            // An account row written by the earlier time-weighted build: 2,097.50 accrued, not yet collected.
            fixture.executeSql("UPDATE bank_tax_accounts SET accrual_numerator = '"
                    + java.math.BigInteger.valueOf(BankTaxAccrual.DAY_MILLIS * 10_000L).multiply(java.math.BigInteger.valueOf(209_750)) + "'");
            var before = await(service.bankSnapshot(player));
            assertEquals(590_000, before.balanceCents()); assertEquals(209_750, before.reservedTaxCents());
            assertEquals(380_250, before.availableCents());
            assertEquals(29_500, before.nextTaxCents(), "the next charge ignores the legacy whole cents");
            var rejected = await(service.prepareCash(withdrawal(player, 5)));
            assertEquals("BANK_TAX_RESERVED", rejected.failureCode()); assertFalse(rejected.prepared());
            assertEquals(before, await(service.bankSnapshot(player)));
            var allowed = withdrawal(player, 3); assertTrue(await(service.prepareCash(allowed)).prepared());
            await(service.completeCash(allowed.operation(), player, allowed.hash()));
            assertEquals(290_000, await(service.bankSnapshot(player)).balanceCents());

            clock.advance(43_200_000);
            var collected = await(service.bankSnapshot(player));
            assertEquals(275_500, collected.balanceCents(), "5% of 2,900 at midnight; the legacy 2,097.50 is not also charged");
            assertEquals(0, collected.reservedTaxCents());
            assertEquals(275_500, collected.availableCents());
            assertEquals(1, fixture.queryLong("SELECT COUNT(*) FROM money_transactions WHERE reason_code = 'BANK_TAX'"));
            var whole = withdrawal(player, 2); assertTrue(await(service.prepareCash(whole)).prepared());
            await(service.completeCash(whole.operation(), player, whole.hash()));
            assertEquals(75_500, await(service.bankSnapshot(player)).balanceCents());
            assertTrue(await(service.reconciliationReport()).healthy());
        }
    }

    private static CashPlan withdrawal(UUID player, int bills) {
        return new CashPlan(UUID.randomUUID(), player, CashPlan.Kind.WITHDRAW, List.of(),
                java.util.stream.IntStream.range(0, bills).mapToObj(i -> CashToken.issue(100_000, 1)).toList(), new byte[]{1}, new byte[]{2});
    }

    @Test void moneyDebitsBeforeMidnightLowerTheChargeAndMidnightSettlesOnceAcrossRestart() throws Exception {
        var clock = new MutableClock();
        try (var fixture = MoneyTestFixture.withClock(root, clock)) {
            var startup = fixture.start();
            assertTrue(startup.storageHealthy(), startup.toString());
            var service = fixture.service();
            UUID player = UUID.randomUUID();
            assertTrue(await(service.credit(UUID.randomUUID(), player, MoneySystemAccount.ADMIN_ADJUSTMENTS,
                    MoneyAmount.ofCents(10_000_000), MoneyTransactionReason.ADMIN_ADJUSTMENT, MoneyMetadata.empty())).applied());
            await(service.configureBankTax(500));
            clock.advance(43_200_000);
            var halfDay = await(service.bankSnapshot(player));
            assertEquals(0, halfDay.reservedTaxCents());
            assertEquals(10_000_000, halfDay.availableCents());
            assertEquals(500_000, halfDay.nextTaxCents());
            var tooMuch = await(service.debit(UUID.randomUUID(), player, MoneySystemAccount.MONEY_SHOP_SINK,
                    MoneyAmount.ofCents(10_000_001), MoneyTransactionReason.MONEY_SHOP_PURCHASE, MoneyMetadata.empty()));
            assertEquals(MoneyTransactionStatus.INSUFFICIENT_FUNDS, tooMuch.status());
            assertEquals("INSUFFICIENT_FUNDS", tooMuch.failureCode(), "no tax is reserved between collections");
            assertTrue(await(service.debit(UUID.randomUUID(), player, MoneySystemAccount.MONEY_SHOP_SINK,
                    MoneyAmount.ofCents(4_000_000), MoneyTransactionReason.MONEY_SHOP_PURCHASE, MoneyMetadata.empty())).applied());
            assertEquals(300_000, await(service.bankSnapshot(player)).nextTaxCents());
            clock.advance(43_200_000);
            assertEquals(5_700_000, await(service.bankSnapshot(player)).balanceCents());
            assertTrue(await(service.reconciliationReport()).healthy());
            assertTrue(fixture.restart().storageHealthy());
            await(fixture.service().sweepBankTax(0, 100));
            assertEquals(5_700_000, await(fixture.service().bankSnapshot(player)).balanceCents());
            assertEquals(1, fixture.queryLong("SELECT COUNT(*) FROM money_transactions WHERE reason_code = 'BANK_TAX'"));
        }
    }

    @Test void creditsAndDebitsAreChargedAtTheCollectionBalanceAndOfflineDaysCompound() throws Exception {
        var clock = new MutableClock();
        try (var fixture = MoneyTestFixture.withClock(root, clock)) {
            fixture.start(); var service = fixture.service(); UUID player = UUID.randomUUID();
            await(service.configureBankTax(500));
            await(service.credit(UUID.randomUUID(), player, MoneySystemAccount.ADMIN_ADJUSTMENTS,
                    MoneyAmount.ofCents(1_000_000), MoneyTransactionReason.ADMIN_ADJUSTMENT, MoneyMetadata.empty()));
            clock.advance(43_200_000);
            await(service.credit(UUID.randomUUID(), player, MoneySystemAccount.ADMIN_ADJUSTMENTS,
                    MoneyAmount.ofCents(1_000_000), MoneyTransactionReason.ADMIN_ADJUSTMENT, MoneyMetadata.empty()));
            clock.advance(43_200_000);
            assertEquals(1_900_000, await(service.bankSnapshot(player)).balanceCents(), "the noon credit pays a full 5%");
            clock.advance(43_200_000);
            assertTrue(await(service.debit(UUID.randomUUID(), player, MoneySystemAccount.MONEY_SHOP_SINK,
                    MoneyAmount.ofCents(400_000), MoneyTransactionReason.MONEY_SHOP_PURCHASE, MoneyMetadata.empty())).applied());
            clock.advance(43_200_000);
            assertEquals(1_425_000, await(service.bankSnapshot(player)).balanceCents(), "the noon debit pays nothing");
            clock.advance(2 * 86_400_000L);
            // 71,250 then 67,687 (half a cent carried) while offline.
            assertEquals(1_286_063, await(service.bankSnapshot(player)).balanceCents());
            assertTrue(await(service.reconciliationReport()).healthy());
        }
    }

    @ParameterizedTest
    @ValueSource(longs = {21_600_000L, 43_200_000L, 216_000_000L})
    void spendingTheWholeBalanceBeforeCollectionOwesNothingAcrossSweepOfflineTimeAndRestart(long elapsedAfterPayment) throws Exception {
        var clock = new MutableClock();
        try (var fixture = MoneyTestFixture.withClock(root, clock)) {
            assertTrue(fixture.start().storageHealthy());
            var service = fixture.service();
            UUID player = UUID.randomUUID();
            assertTrue(await(service.configureBankTax(500)));
            assertTrue(await(service.credit(UUID.randomUUID(), player, MoneySystemAccount.ADMIN_ADJUSTMENTS,
                    MoneyAmount.ofCents(10_000_000), MoneyTransactionReason.ADMIN_ADJUSTMENT,
                    MoneyMetadata.empty())).applied());
            clock.advance(43_200_000);
            var noon = await(service.bankSnapshot(player));
            assertEquals(0, noon.reservedTaxCents());
            assertEquals(10_000_000, noon.availableCents());
            assertEquals(500_000, noon.nextTaxCents());
            var payment = PaymentTax.calculate(MoneyAmount.ofCents(noon.availableCents()), 300);
            assertTrue(await(service.applyBalanced(UUID.randomUUID(), MoneyTransactionReason.TAXED_PLAYER_TRANSFER,
                    payment.postings(player, UUID.randomUUID()), MoneyMetadata.empty())).applied());
            var paid = await(service.bankSnapshot(player));
            assertEquals(0, paid.balanceCents());
            assertEquals(0, paid.nextTaxCents());

            clock.advance(elapsedAfterPayment);
            assertTrue(fixture.restart().storageHealthy());
            service = fixture.service();
            // Exercise the background path first: no player interaction is needed.
            await(service.sweepBankTax(0, 100));
            var after = await(service.bankSnapshot(player));
            assertEquals(0, after.balanceCents());
            assertEquals(0, after.reservedTaxCents());
            assertEquals(0, after.availableCents());
            assertEquals(0, after.nextTaxCents());
            assertEquals(MoneyServiceState.READY, service.state());
            assertTrue(await(service.reconciliationReport()).healthy());
            assertEquals(0, taxPostings(fixture, player));

            assertTrue(fixture.restart().storageHealthy());
            service = fixture.service();
            await(service.sweepBankTax(0, 100));
            assertEquals(after, await(service.bankSnapshot(player)));
            assertEquals(0, taxPostings(fixture, player));
            assertTrue(await(service.credit(UUID.randomUUID(), player, MoneySystemAccount.ADMIN_ADJUSTMENTS,
                    MoneyAmount.ofCents(1_000_000), MoneyTransactionReason.ADMIN_ADJUSTMENT,
                    MoneyMetadata.empty())).applied());
            var credited = await(service.bankSnapshot(player));
            assertEquals(1_000_000, credited.availableCents());
            assertEquals(50_000, credited.nextTaxCents());
            clock.advance(BankTaxAccrual.nextCollection(clock.millis(), 1) - clock.millis());
            await(service.sweepBankTax(0, 100));
            assertEquals(950_000, await(service.bankSnapshot(player)).balanceCents());
            assertEquals(1, taxPostings(fixture, player));
            assertTrue(await(service.reconciliationReport()).healthy());
        }
    }

    @Test void bankSnapshotReportsTheNextChargeRisingAfterACreditAndFallingAfterADebit() throws Exception {
        var clock = new MutableClock();
        try (var fixture = MoneyTestFixture.withClock(root, clock)) {
            assertTrue(fixture.start().storageHealthy());
            var service = fixture.service(); UUID player = UUID.randomUUID();
            assertTrue(await(service.configureBankTax(500)));
            assertTrue(await(service.credit(UUID.randomUUID(), player, MoneySystemAccount.ADMIN_ADJUSTMENTS,
                    MoneyAmount.ofCents(1_000_000), MoneyTransactionReason.ADMIN_ADJUSTMENT, MoneyMetadata.empty())).applied());
            var initial = await(service.bankSnapshot(player));
            assertEquals(50_000, initial.nextTaxCents());
            assertEquals(0, initial.reservedTaxCents());
            assertEquals(1_000_000, initial.availableCents());

            clock.advance(21_600_000);
            assertTrue(await(service.credit(UUID.randomUUID(), player, MoneySystemAccount.ADMIN_ADJUSTMENTS,
                    MoneyAmount.ofCents(1_000_000), MoneyTransactionReason.ADMIN_ADJUSTMENT, MoneyMetadata.empty())).applied());
            var raised = await(service.bankSnapshot(player));
            assertEquals(100_000, raised.nextTaxCents());
            assertTrue(raised.nextTaxCents() > initial.nextTaxCents());

            assertTrue(await(service.debit(UUID.randomUUID(), player, MoneySystemAccount.MONEY_SHOP_SINK,
                    MoneyAmount.ofCents(1_500_000), MoneyTransactionReason.MONEY_SHOP_PURCHASE, MoneyMetadata.empty())).applied());
            var lowered = await(service.bankSnapshot(player));
            assertEquals(500_000, lowered.balanceCents());
            assertEquals(25_000, lowered.nextTaxCents());
            assertTrue(lowered.nextTaxCents() < raised.nextTaxCents());

            clock.advance(64_800_000);
            var collected = await(service.bankSnapshot(player));
            assertEquals(475_000, collected.balanceCents(), "midnight charges exactly the reported next tax");
            assertEquals(23_750, collected.nextTaxCents());
            assertTrue(await(service.reconciliationReport()).healthy());
        }
    }

    @Test void aNewerRateReplacesThePendingOneWithoutRepricingToday() throws Exception {
        var clock = new MutableClock();
        try (var fixture = MoneyTestFixture.withClock(root, clock)) {
            fixture.start(); var service = fixture.service(); UUID player = UUID.randomUUID();
            assertTrue(await(service.configureBankTax(500)));
            await(service.credit(UUID.randomUUID(), player, MoneySystemAccount.ADMIN_ADJUSTMENTS,
                    MoneyAmount.ofCents(1_000_000), MoneyTransactionReason.ADMIN_ADJUSTMENT, MoneyMetadata.empty()));
            clock.advance(43_200_000);
            assertTrue(await(service.configureBankTax(1000)));
            assertTrue(await(service.configureBankTax(2000)), "a pending rate has accrued nothing and is replaced");
            assertEquals(MoneyServiceState.READY, service.state());
            assertEquals(500, await(service.bankSnapshot(player)).dailyBasisPoints());
            assertEquals(2, fixture.queryLong("SELECT COUNT(*) FROM bank_tax_policies"));
            clock.advance(43_200_000);
            assertEquals(950_000, await(service.bankSnapshot(player)).balanceCents());
            assertEquals(2000, await(service.bankSnapshot(player)).dailyBasisPoints());
            clock.advance(86_400_000);
            assertEquals(760_000, await(service.bankSnapshot(player)).balanceCents());
            assertTrue(await(service.reconciliationReport()).healthy());
        }
    }

    @Test void changingTheRateAndBackOnTheSameDayCancelsThePendingRateAcrossRestart() throws Exception {
        var clock = new MutableClock();
        try (var fixture = MoneyTestFixture.withClock(root, clock)) {
            fixture.start(); var service = fixture.service(); UUID player = UUID.randomUUID();
            assertTrue(await(service.configureBankTax(500, 1)));
            await(service.credit(UUID.randomUUID(), player, MoneySystemAccount.ADMIN_ADJUSTMENTS,
                    MoneyAmount.ofCents(1_000_000), MoneyTransactionReason.ADMIN_ADJUSTMENT, MoneyMetadata.empty()));
            clock.advance(43_200_000);
            var noon = await(service.bankSnapshot(player));
            assertEquals(0, noon.reservedTaxCents());
            assertEquals(50_000, noon.nextTaxCents());
            // The owner reloads 3%, then changes their mind back to 5% the same day.
            assertTrue(await(service.configureBankTax(300, 1)));
            assertTrue(await(service.configureBankTax(500, 1)), "no reload failure");
            assertEquals(1, fixture.queryLong("SELECT COUNT(*) FROM bank_tax_policies"),
                    "the pending 3% is gone, nothing new is scheduled");
            assertTrue(fixture.restart().storageHealthy(), "startup re-applies the same 5% without a warning");
            service = fixture.service();
            assertTrue(await(service.configureBankTax(500, 1)));
            clock.advance(43_200_000);
            assertEquals(950_000, await(service.bankSnapshot(player)).balanceCents());
            assertEquals(500, await(service.bankSnapshot(player)).dailyBasisPoints());
            clock.advance(86_400_000);
            assertEquals(902_500, await(service.bankSnapshot(player)).balanceCents(), "5% again, not the unwanted 3%");
            assertTrue(await(service.reconciliationReport()).healthy());
        }
    }

    @Test void effectivePoliciesStayImmutableInTheDatabase() throws Exception {
        var clock = new MutableClock();
        try (var fixture = MoneyTestFixture.withClock(root, clock)) {
            fixture.start(); var service = fixture.service(); UUID player = UUID.randomUUID();
            assertTrue(await(service.configureBankTax(500)));
            await(service.credit(UUID.randomUUID(), player, MoneySystemAccount.ADMIN_ADJUSTMENTS,
                    MoneyAmount.ofCents(1_000_000), MoneyTransactionReason.ADMIN_ADJUSTMENT, MoneyMetadata.empty()));
            clock.advance(43_200_000);
            assertTrue(await(service.configureBankTax(300)));
            clock.advance(43_200_000 + 60_000);
            // The 3% is effective now and has accrued for this player: a later change is a new policy.
            await(service.bankSnapshot(player));
            assertTrue(await(service.configureBankTax(700)));
            assertEquals(3, fixture.queryLong("SELECT COUNT(*) FROM bank_tax_policies"));
            assertThrows(java.sql.SQLException.class, () -> fixture.executeSql(
                    "DELETE FROM bank_tax_policies WHERE effective_at_ms = (SELECT MIN(effective_at_ms) FROM bank_tax_policies)"));
            assertThrows(java.sql.SQLException.class, () -> fixture.executeSql(
                    "DELETE FROM bank_tax_policies WHERE daily_basis_points = 300"));
            assertThrows(java.sql.SQLException.class, () -> fixture.executeSql(
                    "UPDATE bank_tax_policies SET daily_basis_points = 1 WHERE daily_basis_points = 700"));
            assertEquals(3, fixture.queryLong("SELECT COUNT(*) FROM bank_tax_policies"));
        }
    }

    @Test void aRejectedRateLeavesTheRunningPeriodInPlace() throws Exception {
        var clock = new MutableClock();
        long day = 86_400_000L;
        // Start on an odd epoch day so one- and two-day collection boundaries differ below.
        if (Math.floorMod(clock.millis() / day, 2) == 0) clock.advance(day);
        try (var fixture = MoneyTestFixture.withClock(root, clock)) {
            fixture.start(); var service = fixture.service(); UUID player = UUID.randomUUID();
            assertTrue(await(service.configureBankTax(500, 1)));
            await(service.credit(UUID.randomUUID(), player, MoneySystemAccount.ADMIN_ADJUSTMENTS,
                    MoneyAmount.ofCents(1_000_000), MoneyTransactionReason.ADMIN_ADJUSTMENT, MoneyMetadata.empty()));
            clock.advance(day / 2);
            await(service.bankSnapshot(player));
            assertTrue(await(service.configureBankTax(300)));
            // Accrual already past the pending 3% (as after a wall-clock rollback) makes it irreplaceable.
            fixture.executeSql("UPDATE bank_tax_accounts SET accrued_at_ms = accrued_at_ms + " + day);
            long accruedAt = fixture.queryLong("SELECT accrued_at_ms FROM bank_tax_accounts");
            assertNotEquals(BankTaxAccrual.nextCollection(accruedAt, 1), BankTaxAccrual.nextCollection(accruedAt, 2));

            assertFalse(await(service.configureBankTax(700, 2)), "the pending rate cannot be replaced");
            assertEquals(BankTaxAccrual.nextCollection(accruedAt, 1),
                    await(service.bankSnapshot(player)).nextMidnightMillis(), "the rejected period is not applied");
            assertEquals(MoneyServiceState.READY, service.state());

            assertTrue(await(service.configureBankTax(300, 2)), "same rate: accepted, and the period with it");
            assertEquals(BankTaxAccrual.nextCollection(accruedAt, 2),
                    await(service.bankSnapshot(player)).nextMidnightMillis());
        }
    }

    @Test void midnightTaxCollectedByAnOrdinaryDebitOrPaymentKeepsTheLedgerHealthy() throws Exception {
        var clock = new MutableClock();
        try (var fixture = MoneyTestFixture.withClock(root, clock)) {
            assertTrue(fixture.start().storageHealthy());
            var service = fixture.service(); UUID player = UUID.randomUUID(); UUID other = UUID.randomUUID();
            assertTrue(await(service.configureBankTax(500)));
            assertTrue(await(service.credit(UUID.randomUUID(), player, MoneySystemAccount.ADMIN_ADJUSTMENTS,
                    MoneyAmount.ofCents(1_000_000), MoneyTransactionReason.ADMIN_ADJUSTMENT, MoneyMetadata.empty())).applied());
            assertTrue(await(service.credit(UUID.randomUUID(), other, MoneySystemAccount.ADMIN_ADJUSTMENTS,
                    MoneyAmount.ofCents(1_000_000), MoneyTransactionReason.ADMIN_ADJUSTMENT, MoneyMetadata.empty())).applied());
            // Past UTC midnight, with no bank snapshot or sweep having touched either player first.
            clock.advance(86_400_000L + 60_000L);
            UUID debitId = UUID.randomUUID();
            assertTrue(await(service.debit(debitId, player, MoneySystemAccount.MONEY_SHOP_SINK,
                    MoneyAmount.ofCents(10_000), MoneyTransactionReason.MONEY_SHOP_PURCHASE, MoneyMetadata.empty())).applied());
            var payment = PaymentTax.calculate(MoneyAmount.ofCents(20_000), 300);
            assertTrue(await(service.applyBalanced(UUID.randomUUID(), MoneyTransactionReason.TAXED_PLAYER_TRANSFER,
                    payment.postings(other, player), MoneyMetadata.empty())).applied());

            assertEquals(2, fixture.queryLong("SELECT COUNT(*) FROM money_transactions WHERE reason_code = 'BANK_TAX'"));
            assertTrue(fixture.queryLong("SELECT MAX(transaction_sequence) FROM money_transactions WHERE reason_code = 'BANK_TAX' "
                    + "AND transaction_sequence < (SELECT transaction_sequence FROM money_transactions WHERE operation_id = "
                    + hex(debitId) + ")") > 0, "tax must be sequenced before the transaction that collected it");
            assertTrue(await(service.reconciliationReport()).healthy());
            assertTrue(fixture.restart().storageHealthy());
            assertEquals(MoneyServiceState.READY, fixture.service().state());
        }
    }

    @Test void ledgerWrittenByTheOldNestedTaxOrderStillStarts() throws Exception {
        var clock = new MutableClock();
        try (var fixture = MoneyTestFixture.withClock(root, clock)) {
            assertTrue(fixture.start().storageHealthy());
            var service = fixture.service(); UUID player = UUID.randomUUID();
            assertTrue(await(service.configureBankTax(500)));
            assertTrue(await(service.credit(UUID.randomUUID(), player, MoneySystemAccount.ADMIN_ADJUSTMENTS,
                    MoneyAmount.ofCents(1_000_000), MoneyTransactionReason.ADMIN_ADJUSTMENT, MoneyMetadata.empty())).applied());
            clock.advance(86_400_000L + 60_000L);
            UUID debitId = UUID.randomUUID();
            assertTrue(await(service.debit(debitId, player, MoneySystemAccount.MONEY_SHOP_SINK,
                    MoneyAmount.ofCents(10_000), MoneyTransactionReason.MONEY_SHOP_PURCHASE, MoneyMetadata.empty())).applied());
            assertFalse(fixture.shutdown().timedOut());

            // Recreate what the old writer produced: the outer debit holds the earlier sequence
            // number although the nested tax wrote its ledger entries first.
            try (var connection = fixture.openInspectionConnection(); var statement = connection.createStatement()) {
                long tax = fixture.queryLong("SELECT transaction_sequence FROM money_transactions WHERE reason_code = 'BANK_TAX'");
                long debit = fixture.queryLong("SELECT transaction_sequence FROM money_transactions WHERE operation_id = " + hex(debitId));
                assertEquals(tax + 1, debit);
                List<String> triggers = new java.util.ArrayList<>();
                try (var result = statement.executeQuery(
                        "SELECT sql FROM sqlite_master WHERE type = 'trigger' AND tbl_name = 'money_transactions' ORDER BY rowid")) {
                    while (result.next()) triggers.add(result.getString(1));
                }
                try (var result = statement.executeQuery(
                        "SELECT name FROM sqlite_master WHERE type = 'trigger' AND tbl_name = 'money_transactions'")) {
                    List<String> names = new java.util.ArrayList<>();
                    while (result.next()) names.add(result.getString(1));
                    for (String name : names) statement.execute("DROP TRIGGER " + name);
                }
                statement.execute("UPDATE money_transactions SET transaction_sequence = -1 WHERE transaction_sequence = " + tax);
                statement.execute("UPDATE money_transactions SET transaction_sequence = " + tax + " WHERE transaction_sequence = " + debit);
                statement.execute("UPDATE money_transactions SET transaction_sequence = " + debit + " WHERE transaction_sequence = -1");
                for (String trigger : triggers) statement.execute(trigger);
            }

            var startup = fixture.startAfterShutdown();
            assertTrue(startup.storageHealthy(), startup.toString());
            assertTrue(await(fixture.service().reconciliationReport()).healthy());
        }
    }

    @Test void threePercentEveryFortyEightHoursCollectsOncePerPeriodAcrossRestart() throws Exception {
        var clock = new MutableClock();
        long day = 86_400_000L;
        // Start on a two-day boundary (every second UTC midnight since the epoch).
        long offset = Math.floorMod(clock.instant().toEpochMilli(), 2 * day);
        if (offset != 0) clock.advance(2 * day - offset);
        try (var fixture = MoneyTestFixture.withClock(root, clock)) {
            assertTrue(fixture.start().storageHealthy());
            var service = fixture.service(); UUID player = UUID.randomUUID();
            assertTrue(await(service.configureBankTax(150, 2)));
            assertTrue(await(service.credit(UUID.randomUUID(), player, MoneySystemAccount.ADMIN_ADJUSTMENTS,
                    MoneyAmount.ofCents(1_000_000), MoneyTransactionReason.ADMIN_ADJUSTMENT, MoneyMetadata.empty())).applied());
            clock.advance(day + 60_000L);
            var dayOne = await(service.bankSnapshot(player));
            assertEquals(1_000_000, dayOne.balanceCents(), "nothing is removed at the first midnight");
            assertEquals(0, dayOne.reservedTaxCents(), "nothing accrues inside the period");
            assertEquals(30_000, dayOne.nextTaxCents(), "3% per 48 hours on the current balance");
            assertEquals(0, fixture.queryLong("SELECT COUNT(*) FROM money_transactions WHERE reason_code = 'BANK_TAX'"));
            clock.advance(day - 60_000L);
            assertEquals(970_000, await(service.bankSnapshot(player)).balanceCents());
            assertEquals(1, fixture.queryLong("SELECT COUNT(*) FROM money_transactions WHERE reason_code = 'BANK_TAX'"));

            assertTrue(fixture.restart().storageHealthy());
            service = fixture.service();
            service.setBankTaxPeriodDays(2);
            clock.advance(day);
            var dayThree = await(service.bankSnapshot(player));
            assertEquals(970_000, dayThree.balanceCents());
            assertEquals(29_100, dayThree.nextTaxCents());
            assertTrue(await(service.credit(UUID.randomUUID(), player, MoneySystemAccount.ADMIN_ADJUSTMENTS,
                    MoneyAmount.ofCents(30_000), MoneyTransactionReason.ADMIN_ADJUSTMENT, MoneyMetadata.empty())).applied());
            assertEquals(30_000, await(service.bankSnapshot(player)).nextTaxCents(), "a mid-period credit is charged in full");
            clock.advance(day);
            assertEquals(970_000, await(service.bankSnapshot(player)).balanceCents());
            assertEquals(2, fixture.queryLong("SELECT COUNT(*) FROM money_transactions WHERE reason_code = 'BANK_TAX'"));
            assertTrue(await(service.reconciliationReport()).healthy());
        }
    }

    /** BANK_TAX transactions that debited this player (the payment recipient is taxed too). */
    private static long taxPostings(MoneyTestFixture fixture, UUID player) throws Exception {
        return fixture.queryLong("SELECT COUNT(*) FROM money_ledger_entries e JOIN money_transactions t USING(operation_id) "
                + "JOIN money_accounts a ON a.account_id = e.account_id WHERE t.reason_code = 'BANK_TAX' AND a.player_uuid = " + hex(player));
    }

    private static String hex(UUID id) {
        return String.format("X'%016x%016x'", id.getMostSignificantBits(), id.getLeastSignificantBits());
    }

    private static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-09-18T00:00:00Z");
        void advance(long millis) { now = now.plusMillis(millis); }
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId zone) { return this; }
        public Instant instant() { return now; }
    }
}
