package com.shotzok.economy.bank;

import com.shotzok.economy.money.MoneyAmount;
import java.math.BigInteger;

/** Exact UTC-day accrual. Persist the returned state atomically with any bank posting. */
public final class BankTaxAccrual {
    public static final long DAY_MILLIS = 86_400_000L;
    private static final BigInteger DENOMINATOR = BigInteger.valueOf(DAY_MILLIS * 10_000L);

    private BankTaxAccrual() { }

    /** Collection period bounds: whole UTC days from one day to thirty. */
    public static final int MINIMUM_PERIOD_DAYS = 1;
    public static final int MAXIMUM_PERIOD_DAYS = 30;

    /**
     * Accrues over an interval with no ordinary balance changes. Whole cents are
     * removed at each midnight; fractional cents carry forward. The caller must
     * accrue before applying every credit or debit, including offline mutations.
     */
    public static Result advance(State state, long nowMillis, int dailyBasisPoints) {
        return advance(state, nowMillis, dailyBasisPoints, 1);
    }

    /**
     * Collection-time tax: at every {@code periodDays}-th UTC midnight, counted from the
     * Unix epoch, the account is charged {@code dailyBasisPoints * periodDays} on the
     * balance it holds at that moment. Nothing accrues between collections, so the next
     * charge follows the balance up and down immediately and nothing is reserved.
     *
     * <p>Accounts that still carry whole cents accrued under the earlier time-weighted
     * rule keep only their sub-cent carry at their first collection, so the switch can
     * never charge both the old accrual and the new charge for the same period.</p>
     */
    public static Result advance(State state, long nowMillis, int dailyBasisPoints, int periodDays) {
        if (nowMillis < state.atMillis()) {
            throw new IllegalArgumentException("Bank time cannot move backwards");
        }
        if (dailyBasisPoints < 0 || dailyBasisPoints > 10_000) {
            throw new IllegalArgumentException("Daily bank tax must be 0..10000 basis points");
        }
        long period = periodMillis(periodDays);
        long at = state.atMillis();
        long balance = state.balanceCents();
        BigInteger numerator = state.accrualNumerator();
        long deducted = 0;
        while (at < nowMillis) {
            // Avoid overflowing an epoch near Long.MAX_VALUE.
            long remainingDay = period - Math.floorMod(at, period);
            long duration = Math.min(nowMillis - at, remainingDay);
            at += duration;
            if (duration == remainingDay) {
                // The charge can never exceed the balance held at the collection.
                BigInteger carry = numerator.mod(DENOMINATOR);
                BigInteger backing = BigInteger.valueOf(balance).multiply(DENOMINATOR).max(carry);
                numerator = carry.add(BigInteger.valueOf(balance)
                        .multiply(BigInteger.valueOf(dailyBasisPoints))
                        .multiply(BigInteger.valueOf(period))).min(backing);
                BigInteger[] quotient = numerator.divideAndRemainder(DENOMINATOR);
                long tax = quotient[0].longValueExact();
                if (tax > balance) throw new IllegalStateException("Unbacked bank tax accrual");
                balance -= tax;
                deducted = Math.addExact(deducted, tax);
                numerator = quotient[1];
                // Empty accounts accrue nothing; keep fractional carry without a day loop.
                if (balance == 0) at = nowMillis;
            }
        }
        return new Result(new State(at, balance, numerator), deducted);
    }

    public static long periodMillis(int periodDays) {
        if (periodDays < MINIMUM_PERIOD_DAYS || periodDays > MAXIMUM_PERIOD_DAYS) {
            throw new IllegalArgumentException("Bank tax period must be 1..30 days");
        }
        return periodDays * DAY_MILLIS;
    }

    /** The first collection boundary strictly after {@code atMillis}. */
    public static long nextCollection(long atMillis, int periodDays) {
        long period = periodMillis(periodDays);
        return Math.addExact(atMillis - Math.floorMod(atMillis, period), period);
    }

    public record State(long atMillis, long balanceCents, BigInteger accrualNumerator) {
        public State {
            if (atMillis < 0 || balanceCents < 0 || balanceCents > MoneyAmount.HARD_MAX_CENTS
                    || accrualNumerator == null || accrualNumerator.signum() < 0
                    || accrualNumerator.compareTo(BigInteger.valueOf(balanceCents)
                            .multiply(DENOMINATOR).add(DENOMINATOR)) >= 0) {
                throw new IllegalArgumentException("Invalid bank tax state");
            }
        }

        public static State initial(long atMillis, long balanceCents) {
            return new State(atMillis, balanceCents, BigInteger.ZERO);
        }

        /**
         * Whole cents still owed. Collection-time tax leaves only a sub-cent carry between
         * collections, so this is 0 unless the account still holds accrual from the earlier
         * time-weighted rule, which stays reserved until its first collection.
         */
        public long reservedCents() {
            return Math.min(balanceCents, accrualNumerator.divide(DENOMINATOR).longValueExact());
        }

        /** What the next collection will charge if the balance stays as it is now. */
        public long nextChargeCents(int dailyBasisPoints, int periodDays) {
            BigInteger charge = BigInteger.valueOf(balanceCents).multiply(BigInteger.valueOf(dailyBasisPoints))
                    .multiply(BigInteger.valueOf(periodMillis(periodDays)))
                    .add(accrualNumerator.mod(DENOMINATOR)).divide(DENOMINATOR);
            return Math.min(balanceCents, charge.longValueExact());
        }

        public long availableCents() { return balanceCents - reservedCents(); }

        public State withBalance(long newBalanceCents) {
            if (newBalanceCents < reservedCents()) throw new IllegalArgumentException("Tax is reserved");
            return new State(atMillis, newBalanceCents, accrualNumerator);
        }
    }

    public record Result(State state, long collectedCents) { }
}
