package com.shotzok.economy.player;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.shotzok.economy.money.MoneyAmount;
import org.junit.jupiter.api.Test;

final class PlayerMoneyAmountParsingTest {
    @Test
    void payAcceptsExactPlainAndCompactAmounts() {
        assertEquals(MoneyAmount.parse("125.50"),
                ShotzokPlayerMoneyModule.parsePaymentAmount("125.50"));
        assertEquals(MoneyAmount.parse("1000"),
                ShotzokPlayerMoneyModule.parsePaymentAmount("1k"));
        assertEquals(MoneyAmount.parse("1500000"),
                ShotzokPlayerMoneyModule.parsePaymentAmount("1.5M"));
        assertEquals(MoneyAmount.parse("2000000000"),
                ShotzokPlayerMoneyModule.parsePaymentAmount("2b"));
        assertEquals(MoneyAmount.parse("1000000000000"),
                ShotzokPlayerMoneyModule.parsePaymentAmount("1t"));
        assertEquals(MoneyAmount.parse("1000000000000"),
                ShotzokPlayerMoneyModule.parsePaymentAmount("1T"));
    }

    @Test
    void payStillRejectsAmbiguousOrInexactAmounts() {
        for (String invalid : new String[] {
                "-1k", "+1k", "$1k", "1,000", "1e3", "1.001", " 1k", "1k "}) {
            assertThrows(IllegalArgumentException.class,
                    () -> ShotzokPlayerMoneyModule.parsePaymentAmount(invalid));
        }
    }
}
