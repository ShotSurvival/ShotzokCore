package com.shotzok.economy.sell;

import com.shotzok.economy.money.MoneyAmount;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Lifetime per-material totals derived from a player's completed sell receipts.
 *
 * <p>Receipt lines live inside each receipt's canonical payload rather than in
 * their own table, so this cannot be a SQL {@code GROUP BY}. The totals are
 * folded in memory from decoded receipts instead, which keeps the aggregation
 * entirely outside the Money ledger and its schema.
 */
public record SellMaterialTotals(
        List<Row> rows,
        int receiptsScanned,
        boolean complete
) {
    public SellMaterialTotals {
        rows = List.copyOf(Objects.requireNonNull(rows, "rows"));
        if (receiptsScanned < 0) {
            throw new IllegalArgumentException("receiptsScanned must not be negative");
        }
    }

    /**
     * @param complete false when a scan limit stopped the fold before the
     *                 player's oldest receipt, so callers can say so rather
     *                 than presenting a partial total as a lifetime one.
     */
    public record Row(
            String materialKey,
            long quantity,
            MoneyAmount total,
            long sales,
            Instant lastSoldAt
    ) {
        public Row {
            Objects.requireNonNull(materialKey, "materialKey");
            Objects.requireNonNull(total, "total");
            Objects.requireNonNull(lastSoldAt, "lastSoldAt");
            if (quantity <= 0L || sales <= 0L) {
                throw new IllegalArgumentException("Invalid sell material total.");
            }
        }
    }

    /** Folds receipts into per-material totals, richest material first. */
    public static SellMaterialTotals fold(
            List<CompletedSellReceipt> receipts, boolean complete) {
        Objects.requireNonNull(receipts, "receipts");
        Map<String, Accumulator> byMaterial = new LinkedHashMap<>();
        for (CompletedSellReceipt receipt : receipts) {
            for (CompletedSellReceipt.Line line : receipt.lines()) {
                byMaterial
                        .computeIfAbsent(line.materialKey(), key -> new Accumulator())
                        .add(line, receipt.completedAt());
            }
        }
        List<Row> rows = new ArrayList<>(byMaterial.size());
        byMaterial.forEach((materialKey, accumulator) ->
                rows.add(accumulator.toRow(materialKey)));
        rows.sort(Comparator
                .comparingLong((Row row) -> row.total().cents())
                .reversed()
                .thenComparing(Row::materialKey));
        return new SellMaterialTotals(rows, receipts.size(), complete);
    }

    private static final class Accumulator {
        private long quantity;
        private long cents;
        private long sales;
        private Instant lastSoldAt = Instant.EPOCH;

        private void add(CompletedSellReceipt.Line line, Instant completedAt) {
            // Checked arithmetic: a lifetime total must never silently wrap.
            quantity = Math.addExact(quantity, line.quantity());
            cents = Math.addExact(cents, line.subtotal().cents());
            sales = Math.addExact(sales, 1L);
            if (completedAt.isAfter(lastSoldAt)) {
                lastSoldAt = completedAt;
            }
        }

        private Row toRow(String materialKey) {
            return new Row(
                    materialKey,
                    quantity,
                    MoneyAmount.ofCents(cents),
                    sales,
                    lastSoldAt);
        }
    }
}
