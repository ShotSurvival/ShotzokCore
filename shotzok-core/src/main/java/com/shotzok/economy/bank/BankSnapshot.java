package com.shotzok.economy.bank;

import java.util.UUID;

/**
 * A player's bank view. {@code reservedTaxCents} is tax already owed and not spendable;
 * {@code nextTaxCents} is what the next collection will charge on the current balance.
 */
public record BankSnapshot(UUID playerId, long balanceCents, long reservedTaxCents,
                           long availableCents, int dailyBasisPoints, long nextMidnightMillis,
                           long nextTaxCents) {
    public BankSnapshot(UUID playerId, long balanceCents, long reservedTaxCents,
                        long availableCents, int dailyBasisPoints, long nextMidnightMillis) {
        this(playerId, balanceCents, reservedTaxCents, availableCents, dailyBasisPoints,
                nextMidnightMillis, reservedTaxCents);
    }
}
