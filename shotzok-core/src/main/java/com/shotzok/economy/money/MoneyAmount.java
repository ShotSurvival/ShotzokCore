package com.shotzok.economy.money;

import java.util.Objects;

/**
 * An immutable, locale-independent Money value stored as whole cents.
 *
 * <p>The hard ceiling leaves ample headroom for exact ledger aggregation while
 * still supporting balances up to ninety trillion currency units. Runtime
 * configuration may impose a lower balance or transaction limit.</p>
 */
public record MoneyAmount(long cents) implements Comparable<MoneyAmount> {
    public static final long HARD_MAX_CENTS = 9_000_000_000_000_000L;
    public static final MoneyAmount ZERO = new MoneyAmount(0L);

    public MoneyAmount {
        if (cents < 0L) {
            throw new IllegalArgumentException("Money amount cannot be negative.");
        }
        if (cents > HARD_MAX_CENTS) {
            throw new IllegalArgumentException("Money amount exceeds the supported maximum.");
        }
    }

    public static MoneyAmount ofCents(long cents) {
        return cents == 0L ? ZERO : new MoneyAmount(cents);
    }

    /**
     * Parses an unsigned plain decimal with at most two fractional digits.
     * Signs, grouping separators, whitespace, currency symbols, exponents,
     * leading decimal points, trailing decimal points, and leading zeroes on a
     * multi-digit whole part are intentionally rejected.
     */
    public static MoneyAmount parse(String input) {
        Objects.requireNonNull(input, "input");
        if (input.isEmpty() || input.length() > 32) {
            throw malformed();
        }

        int decimal = input.indexOf('.');
        if (decimal != input.lastIndexOf('.')) {
            throw malformed();
        }

        String whole = decimal < 0 ? input : input.substring(0, decimal);
        String fraction = decimal < 0 ? "" : input.substring(decimal + 1);
        if (whole.isEmpty()
                || (whole.length() > 1 && whole.charAt(0) == '0')
                || (decimal >= 0 && (fraction.isEmpty() || fraction.length() > 2))) {
            throw malformed();
        }

        long wholeValue = 0L;
        for (int index = 0; index < whole.length(); index++) {
            int digit = decimalDigit(whole.charAt(index));
            try {
                wholeValue = Math.addExact(Math.multiplyExact(wholeValue, 10L), digit);
            } catch (ArithmeticException exception) {
                throw tooLarge(exception);
            }
        }

        int fractionValue = 0;
        if (!fraction.isEmpty()) {
            fractionValue = decimalDigit(fraction.charAt(0)) * 10;
            if (fraction.length() == 2) {
                fractionValue += decimalDigit(fraction.charAt(1));
            }
        }

        final long cents;
        try {
            cents = Math.addExact(Math.multiplyExact(wholeValue, 100L), fractionValue);
        } catch (ArithmeticException exception) {
            throw tooLarge(exception);
        }
        if (cents > HARD_MAX_CENTS) {
            throw tooLarge(null);
        }
        return ofCents(cents);
    }

    public MoneyAmount plus(MoneyAmount other) {
        Objects.requireNonNull(other, "other");
        final long result;
        try {
            result = Math.addExact(cents, other.cents);
        } catch (ArithmeticException exception) {
            throw new ArithmeticException("Money addition overflow.");
        }
        if (result > HARD_MAX_CENTS) {
            throw new ArithmeticException("Money addition exceeds the supported maximum.");
        }
        return ofCents(result);
    }

    public MoneyAmount minus(MoneyAmount other) {
        Objects.requireNonNull(other, "other");
        if (other.cents > cents) {
            throw new ArithmeticException("Money subtraction would become negative.");
        }
        return ofCents(cents - other.cents);
    }

    public boolean isZero() {
        return cents == 0L;
    }

    public boolean isPositive() {
        return cents > 0L;
    }

    public String format() {
        long whole = cents / 100L;
        long fraction = cents % 100L;
        return whole + "." + (fraction < 10L ? "0" : "") + fraction;
    }

    @Override
    public int compareTo(MoneyAmount other) {
        return Long.compare(cents, Objects.requireNonNull(other, "other").cents);
    }

    @Override
    public String toString() {
        return format();
    }

    private static int decimalDigit(char value) {
        if (value < '0' || value > '9') {
            throw malformed();
        }
        return value - '0';
    }

    private static IllegalArgumentException malformed() {
        return new IllegalArgumentException("Money amount must be an unsigned plain decimal with at most two decimal places.");
    }

    private static IllegalArgumentException tooLarge(Throwable cause) {
        return new IllegalArgumentException("Money amount exceeds the supported maximum.", cause);
    }
}
