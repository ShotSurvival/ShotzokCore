package com.shotzok.economy.money;

public enum MoneySystemAccount implements MoneyAccountRef {
    SELL_SOURCE("sell_source", MoneySystemAccountPolicy.SOURCE_ONLY, 1),
    // Dormant schema-v1 primitive only. The approved AH design has no tax or listing fee.
    AUCTION_TAX_SINK("auction_tax_sink", MoneySystemAccountPolicy.SINK_ONLY, 1),
    ADMIN_ADJUSTMENTS("admin_adjustments", MoneySystemAccountPolicy.BIDIRECTIONAL, 1),
    RECOVERY_COMPENSATION("recovery_compensation", MoneySystemAccountPolicy.BIDIRECTIONAL, 1),
    /**
     * Holds contributed Bounty value between placement and settlement. Its balance is the
     * authoritative backing for every active bounty liability and is reconciled against
     * {@code bounty_aggregates} on every integrity check.
     */
    BOUNTY_ESCROW("bounty_escrow", MoneySystemAccountPolicy.BIDIRECTIONAL, 6),
    /** Permanent server-shop Money sink; unrelated to auction fees or sell rewards. */
    MONEY_SHOP_SINK("money_shop_sink", MoneySystemAccountPolicy.SINK_ONLY, 7),
    BANK_TAX_SINK("bank_tax_sink", MoneySystemAccountPolicy.SINK_ONLY, 10),
    CASH_BACKING("cash_backing", MoneySystemAccountPolicy.BIDIRECTIONAL, 10),
    PAYMENT_TAX_SINK("payment_tax_sink", MoneySystemAccountPolicy.SINK_ONLY, 10);

    private final String id;
    private final MoneySystemAccountPolicy policy;
    private final int sinceSchemaVersion;

    MoneySystemAccount(String id, MoneySystemAccountPolicy policy, int sinceSchemaVersion) {
        this.id = id;
        this.policy = policy;
        this.sinceSchemaVersion = sinceSchemaVersion;
    }

    public String id() {
        return id;
    }

    public MoneySystemAccountPolicy policy() {
        return policy;
    }

    /**
     * The schema version whose migration seeds this account.
     *
     * <p>Integrity checks are version-aware so an older database — including a pre-migration
     * backup taken during an upgrade — is never failed for lacking an account that its own
     * schema version does not yet define.</p>
     */
    public int sinceSchemaVersion() {
        return sinceSchemaVersion;
    }

    /** True when a database at {@code schemaVersion} is required to hold this account. */
    public boolean expectedAt(int schemaVersion) {
        return schemaVersion >= sinceSchemaVersion;
    }

    /** How many system accounts a database at {@code schemaVersion} must hold. */
    public static int countExpectedAt(int schemaVersion) {
        int expected = 0;
        for (MoneySystemAccount account : values()) {
            if (account.expectedAt(schemaVersion)) {
                expected++;
            }
        }
        return expected;
    }

    /**
     * The system accounts every ShotzokCore database has held since schema version 1.
     *
     * <p>Historical audit rows may predate any later account, so this is the only sound
     * lower bound to hold them to.</p>
     */
    public static int baselineCount() {
        return countExpectedAt(1);
    }

    @Override
    public String stableKey() {
        return "system:" + id;
    }
}
