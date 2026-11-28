package com.shotzok.economy.bank;

import com.shotzok.economy.money.*;
import java.math.BigInteger;
import java.util.*;

public record PaymentTax(MoneyAmount gross, MoneyAmount tax, MoneyAmount received) {
    public static PaymentTax calculate(MoneyAmount amount, int basisPoints) {
        if (!amount.isPositive() || basisPoints < 0 || basisPoints >= 10_000) throw new IllegalArgumentException("Invalid payment tax");
        long tax = BigInteger.valueOf(amount.cents()).multiply(BigInteger.valueOf(basisPoints))
                .divide(BigInteger.valueOf(10_000)).longValueExact();
        return new PaymentTax(amount, MoneyAmount.ofCents(tax), MoneyAmount.ofCents(amount.cents() - tax));
    }
    public List<LedgerPosting> postings(UUID sender, UUID recipient) {
        if (sender.equals(recipient)) throw new IllegalArgumentException("Cannot pay yourself");
        var postings = new ArrayList<LedgerPosting>();
        postings.add(new LedgerPosting(new PlayerMoneyAccount(sender), LedgerDirection.DEBIT, gross));
        postings.add(new LedgerPosting(new PlayerMoneyAccount(recipient), LedgerDirection.CREDIT, received));
        if (tax.isPositive()) postings.add(new LedgerPosting(MoneySystemAccount.PAYMENT_TAX_SINK, LedgerDirection.CREDIT, tax));
        return List.copyOf(postings);
    }
}
