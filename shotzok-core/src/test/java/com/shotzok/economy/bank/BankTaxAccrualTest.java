package com.shotzok.economy.bank;

import static org.junit.jupiter.api.Assertions.*;
import com.shotzok.economy.money.MoneyAmount;
import java.math.BigInteger;
import org.junit.jupiter.api.Test;

class BankTaxAccrualTest {
    private static final long DAY = BankTaxAccrual.DAY_MILLIS;
    /** One cent in accrual-numerator units (the private DENOMINATOR). */
    private static final BigInteger CENT = BigInteger.valueOf(DAY * 10_000L);

    private static BigInteger cents(long whole) { return CENT.multiply(BigInteger.valueOf(whole)); }

    @Test void threePercentPerFortyEightHoursIsCollectedOnlyAtThePeriodBoundary() {
        // 3.00% per 48 hours is stored as 150 basis points per day with a two-day period.
        var halfway = BankTaxAccrual.advance(BankTaxAccrual.State.initial(0, 10_000_000), DAY, 150, 2);
        assertEquals(0, halfway.collectedCents());
        assertEquals(0, halfway.state().reservedCents(), "nothing accrues or is reserved inside the period");
        assertEquals(10_000_000, halfway.state().availableCents());
        assertEquals(300_000, halfway.state().nextChargeCents(150, 2));
        var boundary = BankTaxAccrual.advance(halfway.state(), DAY * 2, 150, 2);
        assertEquals(300_000, boundary.collectedCents());
        assertEquals(9_700_000, boundary.state().balanceCents());
        assertEquals(BigInteger.ZERO, boundary.state().accrualNumerator());
        assertEquals(DAY * 4, BankTaxAccrual.nextCollection(boundary.state().atMillis(), 2));
    }

    @Test void twoDayPeriodDoesNotCompoundWithinThePeriod() {
        var daily = BankTaxAccrual.advance(BankTaxAccrual.State.initial(0, 10_000_000), DAY * 2, 150);
        var periodic = BankTaxAccrual.advance(BankTaxAccrual.State.initial(0, 10_000_000), DAY * 2, 150, 2);
        assertEquals(297_750, daily.collectedCents());
        assertEquals(300_000, periodic.collectedCents());
    }

    @Test void periodOutsideOneToThirtyDaysIsRejected() {
        var state = BankTaxAccrual.State.initial(0, 1_000);
        assertThrows(IllegalArgumentException.class, () -> BankTaxAccrual.advance(state, DAY, 150, 0));
        assertThrows(IllegalArgumentException.class, () -> BankTaxAccrual.advance(state, DAY, 150, 31));
    }

    @Test void fullDayCollectsFivePercentAtMidnight() {
        var result = BankTaxAccrual.advance(BankTaxAccrual.State.initial(0, 10_000_000), DAY, 500);
        assertEquals(500_000, result.collectedCents());
        assertEquals(9_500_000, result.state().availableCents());
        assertEquals(BigInteger.ZERO, result.state().accrualNumerator());
    }

    @Test void depositJustBeforeCollectionIsChargedTheFullPeriodRate() {
        var halfDay = BankTaxAccrual.advance(BankTaxAccrual.State.initial(DAY / 2, 10_000_000), DAY, 500);
        assertEquals(500_000, halfDay.collectedCents());
        var lastMillisecond = BankTaxAccrual.advance(BankTaxAccrual.State.initial(DAY - 1, 10_000_000), DAY, 500);
        assertEquals(500_000, lastMillisecond.collectedCents());
        var twoDayPeriod = BankTaxAccrual.advance(BankTaxAccrual.State.initial(DAY * 2 - 1, 10_000_000), DAY * 2, 150, 2);
        assertEquals(300_000, twoDayPeriod.collectedCents());
    }

    @Test void midnightWithdrawalAvoidsTheChargeButCannotSpendLegacyReservedTax() {
        // Collection-time tax: a balance emptied a millisecond before midnight owes nothing.
        var pending = BankTaxAccrual.advance(BankTaxAccrual.State.initial(0, 10_000_000), DAY - 1, 500);
        assertEquals(0, pending.collectedCents());
        assertEquals(0, pending.state().reservedCents());
        assertEquals(500_000, pending.state().nextChargeCents(500, 1));
        var emptied = BankTaxAccrual.advance(pending.state().withBalance(0), DAY, 500);
        assertEquals(0, emptied.collectedCents());
        assertEquals(0, emptied.state().balanceCents());

        // Whole cents accrued under the earlier time-weighted rule still cannot be spent.
        var legacy = new BankTaxAccrual.State(DAY - 1, 10_000_000, cents(500_000));
        assertEquals(500_000, legacy.reservedCents());
        assertEquals(9_500_000, legacy.availableCents());
        assertThrows(IllegalArgumentException.class, () -> legacy.withBalance(0));
        assertThrows(IllegalArgumentException.class, () -> legacy.withBalance(499_999));
        var settled = BankTaxAccrual.advance(legacy.withBalance(500_000), DAY, 500);
        assertEquals(25_000, settled.collectedCents(), "only the charge on the balance at midnight");
        assertEquals(475_000, settled.state().balanceCents());
        assertEquals(0, settled.state().reservedCents());
        assertEquals(475_000, settled.state().availableCents());
    }

    @Test void offlineDaysCompoundAndReplayDoesNotCollectAgain() {
        var result = BankTaxAccrual.advance(BankTaxAccrual.State.initial(0, 1_000_000), DAY * 2, 500);
        assertEquals(97_500, result.collectedCents());
        var replay = BankTaxAccrual.advance(result.state(), DAY * 2, 500);
        assertEquals(0, replay.collectedCents());
        assertEquals(result.state(), replay.state());
    }

    @Test void wholeBalanceIsSpendableAndSpendingItBeforeCollectionMeansNoTax() {
        var noon = BankTaxAccrual.advance(BankTaxAccrual.State.initial(0, 10_000_000), DAY / 2, 500).state();
        assertEquals(0, noon.reservedCents());
        assertEquals(10_000_000, noon.availableCents());
        var paid = noon.withBalance(0);
        var evening = BankTaxAccrual.advance(paid, DAY * 3 / 4, 500);
        assertEquals(0, evening.state().reservedCents());
        assertEquals(0, evening.state().nextChargeCents(500, 1));
        assertEquals(0, evening.collectedCents());
        var settled = BankTaxAccrual.advance(evening.state(), DAY, 500);
        assertEquals(0, settled.collectedCents());
        assertEquals(0, settled.state().balanceCents());
        assertEquals(BigInteger.ZERO, settled.state().accrualNumerator());
        assertEquals(settled, BankTaxAccrual.advance(paid, DAY, 500));
    }

    @Test void laterCreditsAreChargedInFullAtTheNextCollection() {
        var noon = BankTaxAccrual.advance(BankTaxAccrual.State.initial(0, 10_000_000), DAY / 2, 500).state();
        var paid = noon.withBalance(0);
        var evening = BankTaxAccrual.advance(paid, DAY * 3 / 4, 500).state();
        var credited = evening.withBalance(1_000_000);
        assertEquals(0, credited.reservedCents());
        assertEquals(1_000_000, credited.availableCents());
        assertEquals(50_000, credited.nextChargeCents(500, 1));
        var settled = BankTaxAccrual.advance(credited, DAY, 500);
        assertEquals(50_000, settled.collectedCents());
        assertEquals(950_000, settled.state().balanceCents());
    }

    @Test void capIsIndependentOfPollingAndPreservesEmptyAccountFractionalCarry() {
        var noon = BankTaxAccrual.advance(BankTaxAccrual.State.initial(0, 10_000_000), DAY / 2, 500).state();
        var paid = noon.withBalance(251_000);
        for (int rate : new int[]{500, 10_000}) {
            var incremental = paid;
            long collected = 0;
            for (int hour = 13; hour <= 72; hour++) {
                var next = BankTaxAccrual.advance(incremental, hour * DAY / 24, rate);
                collected += next.collectedCents();
                incremental = next.state();
            }
            var single = BankTaxAccrual.advance(paid, DAY * 3, rate);
            assertEquals(single.state(), incremental);
            assertEquals(single.collectedCents(), collected);
            // 5%: 12,550 + 11,922 (carry 0.5c) + 11,326 (carry 0.9c); 100%: the whole balance once.
            assertEquals(rate == 500 ? 35_798 : 251_000, collected);
        }

        BigInteger fraction = BigInteger.valueOf(DAY * 7_000);
        var empty = new BankTaxAccrual.State(0, 0, fraction);
        var idle = BankTaxAccrual.advance(empty, DAY * 10, 10_000);
        assertEquals(fraction, idle.state().accrualNumerator());
        assertEquals(0, idle.collectedCents());
        var credited = BankTaxAccrual.advance(idle.state().withBalance(100), DAY * 11, 500);
        assertEquals(5, credited.collectedCents());
        assertEquals(fraction, credited.state().accrualNumerator());
    }

    @Test void chargeUsesTheBalanceHeldAtCollectionAfterMidPeriodChanges() {
        // Up, then down: only the balance at the boundary matters, not the time spent at each level.
        var start = BankTaxAccrual.State.initial(0, 1_000_000);
        var raised = BankTaxAccrual.advance(start, DAY / 2, 150, 2);
        assertEquals(0, raised.collectedCents());
        var high = raised.state().withBalance(5_000_000);
        assertEquals(150_000, high.nextChargeCents(150, 2));
        var lowered = BankTaxAccrual.advance(high, DAY * 3 / 2, 150, 2);
        assertEquals(0, lowered.collectedCents());
        var low = lowered.state().withBalance(2_000_000);
        assertEquals(60_000, low.nextChargeCents(150, 2));
        var collected = BankTaxAccrual.advance(low, DAY * 2, 150, 2);
        assertEquals(60_000, collected.collectedCents());
        assertEquals(1_940_000, collected.state().balanceCents());

        // Down, then up just before the boundary: the full rate applies to the raised balance.
        var small = BankTaxAccrual.advance(BankTaxAccrual.State.initial(0, 10_000_000), DAY / 2, 150, 2)
                .state().withBalance(100_000);
        var topped = BankTaxAccrual.advance(small, DAY * 2 - 1, 150, 2).state().withBalance(10_000_000);
        var charged = BankTaxAccrual.advance(topped, DAY * 2, 150, 2);
        assertEquals(300_000, charged.collectedCents());
        assertEquals(9_700_000, charged.state().balanceCents());
    }

    @Test void legacyAccrualStaysReservedUntilTheFirstCollectionThenOnlyCarryAndSnapshotChargeApply() {
        // 250,000.25 cents accrued under the old time-weighted rule before this build.
        BigInteger legacyNumerator = cents(250_000).add(CENT.divide(BigInteger.valueOf(4)));
        var legacy = new BankTaxAccrual.State(DAY / 2, 10_000_000, legacyNumerator);
        assertEquals(250_000, legacy.reservedCents());
        assertEquals(9_750_000, legacy.availableCents());
        assertThrows(IllegalArgumentException.class, () -> legacy.withBalance(249_999));

        var evening = BankTaxAccrual.advance(legacy, DAY * 3 / 4, 500);
        assertEquals(0, evening.collectedCents());
        assertEquals(legacyNumerator, evening.state().accrualNumerator(), "untouched before the boundary");
        assertEquals(250_000, evening.state().reservedCents());

        var spent = evening.state().withBalance(1_000_000);
        assertEquals(50_000, spent.nextChargeCents(500, 1), "the old whole cents are not added to the next charge");
        var first = BankTaxAccrual.advance(spent, DAY, 500);
        assertEquals(50_000, first.collectedCents(), "carry 0.25c + 5% of 1,000,000; never 250,000 + 50,000");
        assertEquals(950_000, first.state().balanceCents());
        assertEquals(CENT.divide(BigInteger.valueOf(4)), first.state().accrualNumerator(), "only the sub-cent carry survives");
        assertEquals(0, first.state().reservedCents());
        assertEquals(950_000, first.state().availableCents());

        // Afterwards the account follows the ordinary collection-time rule.
        var second = BankTaxAccrual.advance(first.state(), DAY * 2, 500);
        assertEquals(47_500, second.collectedCents());
    }

    @Test void nextChargeMatchesTheCollectionAndIsCappedAtTheBalance() {
        long[] balances = {0, 13, 590_442, 10_000_000, MoneyAmount.HARD_MAX_CENTS};
        int[] rates = {0, 1, 150, 500, 10_000};
        int[] periods = {1, 2, 30};
        for (long balance : balances) for (int rate : rates) for (int period : periods) {
            var state = BankTaxAccrual.State.initial(DAY / 3, balance);
            for (int collection = 0; collection < 4; collection++) {
                long predicted = state.nextChargeCents(rate, period);
                assertTrue(predicted <= state.balanceCents());
                var result = BankTaxAccrual.advance(state,
                        BankTaxAccrual.nextCollection(state.atMillis(), period), rate, period);
                assertEquals(predicted, result.collectedCents(),
                        "balance " + balance + ", rate " + rate + ", period " + period + ", collection " + collection);
                state = BankTaxAccrual.advance(result.state(), result.state().atMillis() + DAY / 3, rate, period).state();
            }
        }

        var capped = BankTaxAccrual.State.initial(0, 251_000);
        assertEquals(251_000, capped.nextChargeCents(10_000, 2));
        assertEquals(251_000, capped.nextChargeCents(500, 30), "150% per period is capped at the balance");
        var all = BankTaxAccrual.advance(capped, DAY * 30, 500, 30);
        assertEquals(251_000, all.collectedCents());
        assertEquals(0, all.state().balanceCents());

        var legacy = new BankTaxAccrual.State(DAY / 2, 1_000_000, cents(250_000).add(CENT.divide(BigInteger.TWO)));
        assertEquals(50_000, legacy.nextChargeCents(500, 1));
        assertEquals(50_000, BankTaxAccrual.advance(legacy, DAY, 500).collectedCents());
    }

    @Test void frequentUpdatesCannotRoundAwayTax() {
        var start = BankTaxAccrual.State.initial(0, 13);
        var incremental = start;
        long collected = 0;
        for (int hour = 1; hour <= 72; hour++) {
            var next = BankTaxAccrual.advance(incremental, hour * DAY / 24, 500);
            incremental = next.state();
            collected += next.collectedCents();
        }
        var single = BankTaxAccrual.advance(start, DAY * 3, 500);
        assertEquals(single.state(), incremental);
        assertEquals(single.collectedCents(), collected);
        assertEquals(1, collected);
    }

    @Test void maximumBalanceDoesNotOverflowAndZeroRateDoesNotCharge() {
        var start = BankTaxAccrual.State.initial(0, MoneyAmount.HARD_MAX_CENTS);
        assertEquals(MoneyAmount.HARD_MAX_CENTS / 20,
                BankTaxAccrual.advance(start, DAY, 500).collectedCents());
        assertEquals(0, BankTaxAccrual.advance(start, DAY * 365, 0).collectedCents());
    }

    @Test void invalidRatesAndClockRegressionAreRejected() {
        var start = BankTaxAccrual.State.initial(DAY, 100);
        assertThrows(IllegalArgumentException.class, () -> BankTaxAccrual.advance(start, DAY - 1, 500));
        assertThrows(IllegalArgumentException.class, () -> BankTaxAccrual.advance(start, DAY, -1));
        assertThrows(IllegalArgumentException.class, () -> BankTaxAccrual.advance(start, DAY, 10_001));
    }
}
