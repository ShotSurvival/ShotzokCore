package com.shotzok.economy.money;

import java.util.Set;

public enum MoneyTransactionReason {
    SELL(Set.of(MoneySystemAccount.SELL_SOURCE), true),
    AUCTION_SETTLEMENT(
            Set.of(MoneySystemAccount.AUCTION_TAX_SINK),
            Set.of(),
            false,
            true),
    // Historical schema-v1 decode only; live AH tax and listing-fee writes are forbidden.
    AUCTION_TAX(
            Set.of(MoneySystemAccount.AUCTION_TAX_SINK),
            Set.of(),
            true,
            false),
    PLAYER_TRANSFER(Set.of(), false),
    ADMIN_ADJUSTMENT(Set.of(MoneySystemAccount.ADMIN_ADJUSTMENTS), true),
    RECOVERY_COMPENSATION(Set.of(MoneySystemAccount.RECOVERY_COMPENSATION), true),
    /** Contributor debit paired with the bounty escrow credit. No tax and no fee. */
    BOUNTY_PLACEMENT(Set.of(MoneySystemAccount.BOUNTY_ESCROW), true),
    /** Bounty escrow debit paired with the single recipient credit. No tax and no fee. */
    BOUNTY_PAYOUT(Set.of(MoneySystemAccount.BOUNTY_ESCROW), true),
    MONEY_SHOP_PURCHASE(Set.of(MoneySystemAccount.MONEY_SHOP_SINK), true),
    BANK_TAX(Set.of(MoneySystemAccount.BANK_TAX_SINK), true),
    CASH_WITHDRAWAL(Set.of(MoneySystemAccount.CASH_BACKING), true),
    CASH_DEPOSIT(Set.of(MoneySystemAccount.CASH_BACKING), true),
    TAXED_PLAYER_TRANSFER(Set.of(MoneySystemAccount.PAYMENT_TAX_SINK), false);

    private final Set<MoneySystemAccount> persistedSystemAccounts;
    private final Set<MoneySystemAccount> liveSystemAccounts;
    private final boolean systemAccountRequired;
    private final boolean liveWriteAllowed;

    MoneyTransactionReason(Set<MoneySystemAccount> allowedSystemAccounts, boolean systemAccountRequired) {
        this(allowedSystemAccounts, allowedSystemAccounts, systemAccountRequired, true);
    }

    MoneyTransactionReason(
            Set<MoneySystemAccount> persistedSystemAccounts,
            Set<MoneySystemAccount> liveSystemAccounts,
            boolean systemAccountRequired,
            boolean liveWriteAllowed
    ) {
        this.persistedSystemAccounts = persistedSystemAccounts;
        this.liveSystemAccounts = liveSystemAccounts;
        this.systemAccountRequired = systemAccountRequired;
        this.liveWriteAllowed = liveWriteAllowed;
    }

    public boolean liveWriteAllowed() {
        return liveWriteAllowed;
    }

    public boolean accepts(Set<MoneySystemAccount> usedSystemAccounts) {
        return liveWriteAllowed
                && liveSystemAccounts.containsAll(usedSystemAccounts)
                && (!systemAccountRequired || !usedSystemAccounts.isEmpty());
    }

    public boolean acceptsPersisted(Set<MoneySystemAccount> usedSystemAccounts) {
        return persistedSystemAccounts.containsAll(usedSystemAccounts)
                && (!systemAccountRequired || !usedSystemAccounts.isEmpty());
    }
}
