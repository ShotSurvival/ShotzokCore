package com.shotzok.economy.sell;

import com.shotzok.economy.money.MoneyAmount;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SellMaterialTotalsTest {
    private static CompletedSellReceipt receipt(
            long sequence, long epochMillis, CompletedSellReceipt.Line... lines) {
        long total = 0L;
        for (CompletedSellReceipt.Line line : lines) {
            total += line.subtotal().cents();
        }
        return new CompletedSellReceipt(
                sequence,
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                MoneyAmount.ofCents(total),
                List.of(lines),
                new byte[32],
                "a".repeat(64),
                Instant.ofEpochMilli(epochMillis),
                new byte[32]);
    }

    private static CompletedSellReceipt.Line line(
            String material, long quantity, long cents) {
        return new CompletedSellReceipt.Line(
                material, quantity, MoneyAmount.ofCents(cents));
    }

    @Test
    void quantitiesMoneyAndSaleCountsAccumulatePerMaterial() {
        SellMaterialTotals totals = SellMaterialTotals.fold(List.of(
                receipt(3L, 3_000L, line("minecraft:sea_pickle", 100L, 300L)),
                receipt(2L, 2_000L,
                        line("minecraft:dirt", 64L, 1_600L),
                        line("minecraft:sea_pickle", 50L, 150L)),
                receipt(1L, 1_000L, line("minecraft:sea_pickle", 10L, 30L))
        ), true);

        assertEquals(3, totals.receiptsScanned());
        assertTrue(totals.complete());
        assertEquals(2, totals.rows().size());

        // Dirt earned the most, so it sorts first.
        SellMaterialTotals.Row dirt = totals.rows().getFirst();
        assertEquals("minecraft:dirt", dirt.materialKey());
        assertEquals(64L, dirt.quantity());
        assertEquals(1_600L, dirt.total().cents());
        assertEquals(1L, dirt.sales());

        SellMaterialTotals.Row pickles = totals.rows().get(1);
        assertEquals("minecraft:sea_pickle", pickles.materialKey());
        assertEquals(160L, pickles.quantity());
        assertEquals(480L, pickles.total().cents());
        assertEquals(3L, pickles.sales());
    }

    @Test
    void theLastSoldTimeIsTheNewestSaleRegardlessOfOrder() {
        SellMaterialTotals totals = SellMaterialTotals.fold(List.of(
                receipt(1L, 5_000L, line("minecraft:dirt", 1L, 25L)),
                receipt(2L, 9_000L, line("minecraft:dirt", 1L, 25L)),
                receipt(3L, 7_000L, line("minecraft:dirt", 1L, 25L))
        ), true);

        assertEquals(
                Instant.ofEpochMilli(9_000L),
                totals.rows().getFirst().lastSoldAt());
    }

    @Test
    void anIncompleteScanIsReportedRatherThanPresentedAsLifetime() {
        SellMaterialTotals totals = SellMaterialTotals.fold(
                List.of(receipt(1L, 1_000L, line("minecraft:dirt", 1L, 25L))),
                false);

        assertFalse(totals.complete(),
                "a truncated scan must not claim to be a lifetime total");
    }

    @Test
    void noReceiptsProducesNoRows() {
        SellMaterialTotals totals = SellMaterialTotals.fold(List.of(), true);
        assertEquals(List.of(), totals.rows());
        assertEquals(0, totals.receiptsScanned());
    }

    @Test
    void aLifetimeTotalBeyondTheMoneyCeilingFailsLoudly() {
        // Each half is representable; their sum is not. The fold must reject
        // that rather than presenting a wrapped or truncated lifetime figure.
        long half = 5_000_000_000_000_000L;
        List<CompletedSellReceipt> many = List.of(
                receipt(1L, 1_000L, line("minecraft:dirt", 1L, half)),
                receipt(2L, 2_000L, line("minecraft:dirt", 1L, half)));

        assertThrows(IllegalArgumentException.class,
                () -> SellMaterialTotals.fold(many, true));
    }
}
