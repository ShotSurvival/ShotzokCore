package com.shotzok.economy.money;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;

class MoneyAmountTest {
    @Test
    void parsesAndFormatsExactCentsWithoutLocaleOrFloatingPoint() {
        assertSame(MoneyAmount.ZERO, MoneyAmount.parse("0"));
        assertSame(MoneyAmount.ZERO, MoneyAmount.parse("0.00"));
        assertEquals(1L, MoneyAmount.parse("0.01").cents());
        assertEquals(100L, MoneyAmount.parse("1").cents());
        assertEquals(120L, MoneyAmount.parse("1.2").cents());
        assertEquals(123L, MoneyAmount.parse("1.23").cents());
        assertEquals("123456789.07", MoneyAmount.parse("123456789.07").format());
        assertEquals("123456789.07", MoneyAmount.parse("123456789.07").toString());
    }

    @Test
    void parsingAndFormattingIgnoreTheProcessLocale() {
        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.FRANCE);
            assertEquals("1234.50", MoneyAmount.parse("1234.50").format());
            assertThrows(IllegalArgumentException.class, () -> MoneyAmount.parse("1234,50"));
        } finally {
            Locale.setDefault(previous);
        }
    }

    @Test
    void rejectsEveryNonCanonicalOrInexactInputForm() {
        List<String> invalid = List.of(
                "",
                " ",
                " 1",
                "1 ",
                "+1",
                "-1",
                ".5",
                "1.",
                "00",
                "01",
                "00.01",
                "1.234",
                "1e2",
                "1E2",
                "1,00",
                "$1",
                "NaN",
                "Infinity",
                "１",
                "9".repeat(33));

        for (String input : invalid) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> MoneyAmount.parse(input),
                    () -> "Expected rejection for input <" + input + ">");
        }
        assertThrows(NullPointerException.class, () -> MoneyAmount.parse(null));
    }

    @Test
    void enforcesTheHardCeilingAtConstructionParsingAndAddition() {
        MoneyAmount maximum = MoneyAmount.ofCents(MoneyAmount.HARD_MAX_CENTS);

        assertEquals("90000000000000.00", maximum.format());
        assertEquals(maximum, MoneyAmount.parse("90000000000000.00"));
        assertThrows(
                IllegalArgumentException.class,
                () -> MoneyAmount.ofCents(MoneyAmount.HARD_MAX_CENTS + 1L));
        assertThrows(
                IllegalArgumentException.class,
                () -> MoneyAmount.parse("90000000000000.01"));
        assertThrows(
                ArithmeticException.class,
                () -> maximum.plus(MoneyAmount.ofCents(1L)));
        assertThrows(IllegalArgumentException.class, () -> MoneyAmount.ofCents(-1L));
    }

    @Test
    void arithmeticNeverWrapsOrCreatesNegativeMoney() {
        MoneyAmount oneDollar = MoneyAmount.parse("1.00");
        MoneyAmount quarter = MoneyAmount.parse("0.25");

        assertEquals(MoneyAmount.parse("1.25"), oneDollar.plus(quarter));
        assertEquals(MoneyAmount.parse("0.75"), oneDollar.minus(quarter));
        assertThrows(ArithmeticException.class, () -> quarter.minus(oneDollar));
        assertTrue(oneDollar.isPositive());
        assertFalse(oneDollar.isZero());
        assertTrue(MoneyAmount.ZERO.isZero());
        assertEquals(0, oneDollar.compareTo(MoneyAmount.ofCents(100L)));
        assertTrue(oneDollar.compareTo(quarter) > 0);
    }
}
