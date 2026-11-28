package com.shotzok.economy.bank;

import com.shotzok.economy.money.*;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PaymentTaxTest {
    @Test void millionPaymentBurnsThreePercentAndPostingsBalance() {
        var tax = PaymentTax.calculate(MoneyAmount.parse("1000000"), 300);
        assertEquals(MoneyAmount.parse("970000"), tax.received()); assertEquals(MoneyAmount.parse("30000"), tax.tax());
        var postings = tax.postings(UUID.randomUUID(), UUID.randomUUID());
        assertEquals(3, postings.size());
        assertEquals(0, postings.stream().mapToLong(p -> p.amount().cents() * (p.direction() == LedgerDirection.DEBIT ? -1 : 1)).sum());
    }
    @Test void fractionsRoundDownToCentsWithoutOverflowAtMoneyLimit() {
        assertEquals(0, PaymentTax.calculate(MoneyAmount.ofCents(1), 300).tax().cents());
        var tax = PaymentTax.calculate(MoneyAmount.ofCents(MoneyAmount.HARD_MAX_CENTS), 9999);
        assertEquals(MoneyAmount.HARD_MAX_CENTS, tax.received().cents() + tax.tax().cents());
    }
}
