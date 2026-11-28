package com.shotzok.economy.sell;

import com.shotzok.economy.money.MoneyAmount;
import java.util.Objects;

/** Locale-independent exact and compact display formatting; settlement always uses cents. */
public final class SellValueFormatter {
    private static final long[] SCALES = {
            100_000_000_000_000L,
            100_000_000_000L,
            100_000_000L,
            100_000L
    };
    private static final String[] SUFFIXES = {"T", "B", "M", "K"};

    private SellValueFormatter() {
    }

    public static String exact(MoneyAmount amount, String symbol) {
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(symbol, "symbol");
        long cents = amount.cents();
        long whole = cents / 100L;
        long fraction = cents % 100L;
        if (fraction == 0L) {
            return symbol + whole;
        }
        if (fraction % 10L == 0L) {
            return symbol + whole + "." + (fraction / 10L);
        }
        return symbol + whole + "." + (fraction < 10L ? "0" : "") + fraction;
    }

    public static String compact(MoneyAmount amount, String symbol) {
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(symbol, "symbol");
        long cents = amount.cents();
        for (int index = 0; index < SCALES.length; index++) {
            long scale = SCALES[index];
            if (cents >= scale) {
                long tenths = cents / (scale / 10L);
                long whole = tenths / 10L;
                long decimal = tenths % 10L;
                return symbol + whole + (decimal == 0L ? "" : "." + decimal) + SUFFIXES[index];
            }
        }
        return exact(amount, symbol);
    }
}
