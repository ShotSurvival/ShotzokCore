package com.shotzok.economy.sell;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.shotzok.economy.money.MoneyAmount;
import java.util.EnumMap;
import org.bukkit.Material;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class SellValueFormatterTest {
    @BeforeAll
    static void installPaperRegistry() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void exactAndCompactFormattingIsDeterministicAndTrimsOnlyDisplayZeros() {
        assertEquals("$0", SellValueFormatter.exact(MoneyAmount.ZERO, "$"));
        assertEquals("$0.01", SellValueFormatter.exact(MoneyAmount.ofCents(1), "$"));
        assertEquals("$0.1", SellValueFormatter.exact(MoneyAmount.ofCents(10), "$"));
        assertEquals("$1", SellValueFormatter.exact(MoneyAmount.ofCents(100), "$"));
        assertEquals("$9.25", SellValueFormatter.exact(MoneyAmount.ofCents(925), "$"));
        assertEquals("$999.99", SellValueFormatter.compact(MoneyAmount.ofCents(99_999), "$"));
        assertEquals("$1K", SellValueFormatter.compact(MoneyAmount.ofCents(100_000), "$"));
        assertEquals("$1.9K", SellValueFormatter.compact(MoneyAmount.ofCents(199_999), "$"));
        assertEquals("$26.6K", SellValueFormatter.compact(MoneyAmount.ofCents(2_665_999), "$"));
        assertEquals("$414K", SellValueFormatter.compact(MoneyAmount.ofCents(41_400_000), "$"));
        assertEquals("$100M", SellValueFormatter.compact(
                MoneyAmount.parse("100000000"), "$"));
        assertEquals("$1.2M", SellValueFormatter.compact(MoneyAmount.ofCents(123_456_789), "$"));
        assertEquals("$1B", SellValueFormatter.compact(MoneyAmount.ofCents(100_000_000_000L), "$"));
        assertEquals("$1T", SellValueFormatter.compact(MoneyAmount.ofCents(100_000_000_000_000L), "$"));
        assertEquals(
                "$90T",
                SellValueFormatter.compact(MoneyAmount.ofCents(MoneyAmount.HARD_MAX_CENTS), "$"));
    }

    @Test
    void stackValuationUsesExactCentsAndRejectsOverflowOrInvalidAmount() {
        EnumMap<Material, MoneyAmount> prices = new EnumMap<>(Material.class);
        prices.put(Material.STONE, MoneyAmount.ofCents(25));
        SellPriceSnapshot snapshot = new SellPriceSnapshot(prices, "test");
        assertEquals(MoneyAmount.ofCents(1_600), snapshot.stackValue(Material.STONE, 64));
        assertThrows(IllegalArgumentException.class, () -> snapshot.stackValue(Material.STONE, 0));
        assertThrows(IllegalArgumentException.class, () -> snapshot.unitPrice(Material.DIRT));
    }
}
