package com.shotzok.bounty;

/** Authoritative outcome of a bounty storage operation. */
public enum BountyStorageStatus {
    /** The operation committed durably for the first time. */
    APPLIED,
    /** The same operation UUID had already committed; nothing changed. */
    ALREADY_APPLIED,
    /** The target holds no active bounty, so no Money moved. */
    NO_BOUNTY,
    /** A configured contribution or aggregate limit refused the placement. */
    LIMIT_EXCEEDED,
    /** The Money ledger durably rejected the posting, for example insufficient funds. */
    MONEY_REJECTED,
    /** The operation UUID was reused with a different payload; nothing changed. */
    CONFLICTING_IDEMPOTENCY_KEY,
    /** Money routing authority was unsafe, so the operation failed closed. */
    ROUTING_CONFLICT,
    /** Storage was unavailable or overloaded; nothing was written. */
    STORAGE_UNAVAILABLE,
    /** The service was shutting down; nothing was written. */
    SERVICE_CLOSING,
    /**
     * The durable outcome is genuinely unknown. Recovery must retry the identical
     * operation UUID and must never issue a second debit or payout.
     */
    COMMIT_OUTCOME_UNKNOWN;

    /** True when the caller may treat the bounty state as durably advanced. */
    public boolean settled() {
        return this == APPLIED || this == ALREADY_APPLIED;
    }
}
