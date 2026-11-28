package com.shotzok.bounty;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.shotzok.economy.money.CompactMoneyParser;
import com.shotzok.economy.money.MoneyAmount;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The shared compact Money parser is exact, and rejects everything ambiguous. */
class BountyMoneyParsingTest {
    @Test
    @DisplayName("ordinary and compact amounts parse to exact cents")
    void parsesExactAmounts() {
        assertEquals(MoneyAmount.ofCents(10_000L), CompactMoneyParser.parse("100"));
        assertEquals(MoneyAmount.ofCents(10_025L), CompactMoneyParser.parse("100.25"));
        assertEquals(MoneyAmount.ofCents(100_000L), CompactMoneyParser.parse("1k"));
        assertEquals(MoneyAmount.ofCents(10_000_000L), CompactMoneyParser.parse("100k"));
        assertEquals(MoneyAmount.ofCents(150_000_000L), CompactMoneyParser.parse("1.5m"));
        assertEquals(MoneyAmount.ofCents(1_000_000_000L), CompactMoneyParser.parse("10m"));
        assertEquals(MoneyAmount.ofCents(100_000_000_000L), CompactMoneyParser.parse("1b"));
        assertEquals(MoneyAmount.ofCents(100_000_000_000_000L),
                CompactMoneyParser.parse("1t"));
    }

    @Test
    @DisplayName("suffixes are case-insensitive")
    void suffixesAreCaseInsensitive() {
        assertEquals(CompactMoneyParser.parse("10k"), CompactMoneyParser.parse("10K"));
        assertEquals(CompactMoneyParser.parse("1.5m"), CompactMoneyParser.parse("1.5M"));
        assertEquals(CompactMoneyParser.parse("2b"), CompactMoneyParser.parse("2B"));
        assertEquals(CompactMoneyParser.parse("1t"), CompactMoneyParser.parse("1T"));
    }

    @Test
    @DisplayName("a fractional compact amount keeps every cent")
    void keepsExactCentsUnderScaling() {
        // 1.25k is exactly $1,250.00 and never routes through a binary floating point value.
        assertEquals(MoneyAmount.ofCents(125_000L), CompactMoneyParser.parse("1.25k"));
        assertEquals("1250.00", CompactMoneyParser.parse("1.25k").format());
    }

    @ParameterizedTest
    @DisplayName("malformed, signed, exponent and over-precise text is rejected")
    @ValueSource(strings = {
        "", " ", "k", "m", "b", "1kk", "1k1", "-1", "-1k", "+1", "+1k",
        "1e3", "1E3", "NaN", "Infinity", "1,000", "1 000", "$100", "100$",
        "1.", ".5", "1.234", "1.234k", "0100", "1..5", "1.5.5", "abc", "1 k",
        "０", "1_000"
    })
    void rejectsMalformed(String input) {
        assertThrows(IllegalArgumentException.class, () -> CompactMoneyParser.parse(input));
    }

    @Test
    @DisplayName("overflow past the Money ceiling is rejected rather than wrapping")
    void rejectsOverflow() {
        assertThrows(IllegalArgumentException.class, () -> CompactMoneyParser.parse("999999b"));
        assertThrows(IllegalArgumentException.class,
                () -> CompactMoneyParser.parse("90000000000000000"));
        assertThrows(IllegalArgumentException.class, () -> CompactMoneyParser.parse("99999999b"));
    }

    @Test
    @DisplayName("zero parses but is refused where a positive amount is required")
    void rejectsZeroWhenPositiveRequired() {
        assertEquals(MoneyAmount.ZERO, CompactMoneyParser.parse("0"));
        assertEquals(MoneyAmount.ZERO, CompactMoneyParser.parse("0.00"));
        assertThrows(IllegalArgumentException.class, () -> CompactMoneyParser.parsePositive("0"));
        assertThrows(IllegalArgumentException.class,
                () -> CompactMoneyParser.parsePositive("0.00"));
        assertThrows(IllegalArgumentException.class, () -> CompactMoneyParser.parsePositive("0k"));
    }

    @Test
    @DisplayName("the largest supported amount is accepted exactly")
    void acceptsTheCeiling() {
        MoneyAmount ceiling = MoneyAmount.ofCents(MoneyAmount.HARD_MAX_CENTS);
        assertEquals(ceiling, CompactMoneyParser.parse(ceiling.format()));
    }
}
