package com.shotzok.economy.money;

import java.util.Locale;
import java.util.Objects;

/**
 * The single shared parser for owner- and player-supplied compact Money amounts.
 *
 * <p>Accepts an unsigned plain decimal with at most two fractional digits, optionally
 * followed by a case-insensitive {@code k}/{@code m}/{@code b}/{@code t} scale suffix. Parsing is
 * exact: every step runs through {@link MoneyAmount} whole-cent arithmetic with checked
 * overflow, so no {@code double} or {@code float} ever participates. Signs, exponents,
 * grouping separators, whitespace, currency symbols and excess precision are rejected by
 * {@link MoneyAmount#parse(String)} before any scaling is applied.</p>
 *
 * <p>The suffix multiplies whole cents, so {@code 1.5m} is exactly {@code $1,500,000.00}
 * and never loses a cent to binary rounding.</p>
 */
public final class CompactMoneyParser {
    private static final long THOUSAND = 1_000L;
    private static final long MILLION = 1_000_000L;
    private static final long BILLION = 1_000_000_000L;
    private static final long TRILLION = 1_000_000_000_000L;

    private CompactMoneyParser() {
    }

    /**
     * Parses a compact amount, allowing zero.
     *
     * @throws IllegalArgumentException when the text is malformed or exceeds Money limits
     */
    public static MoneyAmount parse(String input) {
        Objects.requireNonNull(input, "input");
        String normalized = input.toLowerCase(Locale.ROOT);
        long multiplier = 1L;
        if (!normalized.isEmpty()) {
            multiplier = switch (normalized.charAt(normalized.length() - 1)) {
                case 'k' -> THOUSAND;
                case 'm' -> MILLION;
                case 'b' -> BILLION;
                case 't' -> TRILLION;
                default -> 1L;
            };
            if (multiplier != 1L) {
                normalized = normalized.substring(0, normalized.length() - 1);
            }
        }
        MoneyAmount base = MoneyAmount.parse(normalized);
        if (multiplier == 1L) {
            return base;
        }
        try {
            return MoneyAmount.ofCents(Math.multiplyExact(base.cents(), multiplier));
        } catch (ArithmeticException | IllegalArgumentException exception) {
            throw new IllegalArgumentException(
                    "Money amount exceeds the supported maximum.", exception);
        }
    }

    /**
     * Parses a compact amount that must be strictly positive.
     *
     * @throws IllegalArgumentException when the text is malformed, zero, or out of range
     */
    public static MoneyAmount parsePositive(String input) {
        MoneyAmount amount = parse(input);
        if (!amount.isPositive()) {
            throw new IllegalArgumentException("Money amount must be greater than zero.");
        }
        return amount;
    }
}
