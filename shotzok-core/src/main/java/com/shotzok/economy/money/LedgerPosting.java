package com.shotzok.economy.money;

import java.util.Objects;

public record LedgerPosting(
        MoneyAccountRef account,
        LedgerDirection direction,
        MoneyAmount amount
) {
    public LedgerPosting {
        Objects.requireNonNull(account, "account");
        Objects.requireNonNull(direction, "direction");
        Objects.requireNonNull(amount, "amount");
    }
}
