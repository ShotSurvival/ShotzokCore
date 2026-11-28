package com.shotzok.keyshop;

/**
 * Outcome of an asynchronous Keys deposit through ExcellentEconomy.
 *
 * <p>A boolean cannot tell "the provider refused" from "we do not know whether
 * it committed", and those need opposite handling: a refusal may be retried, an
 * unknown outcome must never be, because the Keys may already be in the
 * player's balance. Callers that keep a durable pending receipt treat
 * {@link #UNKNOWN} as a manual hold.
 */
public enum KeyDepositResult {
    /** The provider reported the deposit as committed. */
    APPLIED,
    /**
     * The deposit was refused before anything could commit: the Keyshop or
     * currency is unavailable, the currency id does not match, the amount is
     * not positive, or the provider reported an unsuccessful operation.
     */
    REJECTED,
    /**
     * The outcome is not known: the provider future failed (timeout, error
     * after commit), completed without an operation, the call itself threw, or
     * its result could not be read. The Keys may or may not have been paid.
     */
    UNKNOWN;

    public boolean applied() {
        return this == APPLIED;
    }
}
