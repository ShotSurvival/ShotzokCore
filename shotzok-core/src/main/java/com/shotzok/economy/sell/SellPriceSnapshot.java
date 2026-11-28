package com.shotzok.economy.sell;

import com.shotzok.economy.money.MoneyAmount;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import org.bukkit.Material;

/** Immutable, complete unit-price catalogue used by both settlement and display. */
public final class SellPriceSnapshot {
    private final Map<Material, MoneyAmount> unitPrices;
    private final String fingerprint;

    SellPriceSnapshot(Map<Material, MoneyAmount> unitPrices, String fingerprint) {
        EnumMap<Material, MoneyAmount> copy = new EnumMap<>(Material.class);
        copy.putAll(Objects.requireNonNull(unitPrices, "unitPrices"));
        this.unitPrices = Collections.unmodifiableMap(copy);
        this.fingerprint = Objects.requireNonNull(fingerprint, "fingerprint");
    }

    /**
     * A catalogue with no prices in it.
     *
     * <p>For packet projection running while Sell is unavailable: the
     * timed-gear countdown has nothing to do with Sell, but it shares the one
     * PacketEvents listener, and that listener needs a projector even when
     * there are no worth lines to draw. Every Material is absent, so
     * {@link #unitPrice} refuses everything and no worth line is produced.
     */
    public static SellPriceSnapshot empty() {
        return new SellPriceSnapshot(Map.of(), "");
    }

    public MoneyAmount unitPrice(Material material) {
        MoneyAmount price = unitPrices.get(Objects.requireNonNull(material, "material"));
        if (price == null) {
            throw new IllegalArgumentException("Material is absent from the sell catalogue: " + material.name());
        }
        return price;
    }

    public MoneyAmount stackValue(Material material, int amount) {
        if (amount <= 0) {
            throw new IllegalArgumentException("Item amount must be positive.");
        }
        long cents;
        try {
            cents = Math.multiplyExact(unitPrice(material).cents(), (long) amount);
        } catch (ArithmeticException exception) {
            throw new ArithmeticException("Sell stack value overflow.");
        }
        return MoneyAmount.ofCents(cents);
    }

    public Map<Material, MoneyAmount> unitPrices() {
        return unitPrices;
    }

    public String fingerprint() {
        return fingerprint;
    }
}
