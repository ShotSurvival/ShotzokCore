package com.shotzok.economy.money;

/** Stable reference to either a player or a declared internal system account. */
public sealed interface MoneyAccountRef permits PlayerMoneyAccount, MoneySystemAccount {
    String stableKey();
}
