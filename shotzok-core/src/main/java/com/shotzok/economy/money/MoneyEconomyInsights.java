package com.shotzok.economy.money;

import java.time.Instant;
import java.util.List;

/** Read-only Money facts. Balances are a current snapshot; flows and activity use the requested window. */
public record MoneyEconomyInsights(Instant capturedAt, long bankCents, long cashBackingCents,
        long activeCashCents, long frozenCashCents, long pendingCashCents, long bountyEscrowCents,
        int accounts, long medianBankCents, double topTenPercentShare,
        List<Flow> flows, List<Action> actions, List<Market> market) {
    public MoneyEconomyInsights {
        flows = List.copyOf(flows);
        actions = List.copyOf(actions);
        market = List.copyOf(market);
    }

    /** Cash backing is counted once. Frozen and pending cash are subsets, not additional money. */
    public long totalCents() { return Math.addExact(Math.addExact(bankCents, cashBackingCents), bountyEscrowCents); }
    public long createdCents() { return flows.stream().mapToLong(Flow::createdCents).sum(); }
    public long destroyedCents() { return flows.stream().mapToLong(Flow::destroyedCents).sum(); }

    public record Flow(String reason, long createdCents, long destroyedCents) { }
    public record Action(String key, long completed, int players) { }
    /** Material groups can contain different item metadata; this is not an inflation index. */
    public record Market(String material, long sales, long quantity, long cents, Double previousUnitCents) {
        public double unitCents() { return quantity == 0 ? Double.NaN : (double) cents / quantity; }
    }
}
