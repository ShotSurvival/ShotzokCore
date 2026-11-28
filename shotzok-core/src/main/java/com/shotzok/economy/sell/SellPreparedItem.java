package com.shotzok.economy.sell;

import com.shotzok.economy.money.MoneyAmount;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Objects;
import org.bukkit.Material;

public final class SellPreparedItem {
    public static final int MAXIMUM_SERIALIZED_BYTES = 1_048_576;
    /** Native chest escrow has no original slot in the player's inventory. */
    public static final int NO_PLAYER_SOURCE_SLOT = -1;

    private final int ordinal;
    private final int displaySlot;
    private final int sourceSlot;
    private final Material material;
    private final int quantity;
    private final byte[] itemBytes;
    private final byte[] itemSha256;
    private final MoneyAmount unitPrice;
    private final MoneyAmount lineTotal;

    public SellPreparedItem(
            int ordinal,
            int displaySlot,
            int sourceSlot,
            Material material,
            int quantity,
            byte[] itemBytes,
            byte[] itemSha256,
            MoneyAmount unitPrice,
            MoneyAmount lineTotal
    ) {
        if (ordinal < 0 || ordinal > 52 || displaySlot < 0 || displaySlot > 52
                || sourceSlot < NO_PLAYER_SOURCE_SLOT || sourceSlot > 35
                || quantity <= 0 || quantity > 4096) {
            throw new IllegalArgumentException("Invalid prepared sell item coordinates or quantity.");
        }
        this.ordinal = ordinal;
        this.displaySlot = displaySlot;
        this.sourceSlot = sourceSlot;
        this.material = Objects.requireNonNull(material, "material");
        if (material.isLegacy() || !material.isItem() || material == Material.AIR) {
            throw new IllegalArgumentException("Prepared sell material is not an item.");
        }
        this.quantity = quantity;
        this.itemBytes = Objects.requireNonNull(itemBytes, "itemBytes").clone();
        this.itemSha256 = Objects.requireNonNull(itemSha256, "itemSha256").clone();
        if (this.itemBytes.length == 0 || this.itemBytes.length > MAXIMUM_SERIALIZED_BYTES
                || this.itemSha256.length != 32
                || !MessageDigest.isEqual(
                this.itemSha256,
                SellPayloadCodec.sha256(this.itemBytes))) {
            throw new IllegalArgumentException("Invalid prepared sell item serialization.");
        }
        this.unitPrice = Objects.requireNonNull(unitPrice, "unitPrice");
        this.lineTotal = Objects.requireNonNull(lineTotal, "lineTotal");
        if (!unitPrice.isPositive() || !lineTotal.isPositive()
                || lineTotal.cents() != Math.multiplyExact(unitPrice.cents(), (long) quantity)) {
            throw new IllegalArgumentException("Prepared sell price is invalid.");
        }
    }

    public int ordinal() { return ordinal; }
    public int displaySlot() { return displaySlot; }
    public int sourceSlot() { return sourceSlot; }
    public boolean hasPlayerSourceSlot() { return sourceSlot != NO_PLAYER_SOURCE_SLOT; }
    public Material material() { return material; }
    public int quantity() { return quantity; }
    public byte[] itemBytes() { return itemBytes.clone(); }
    public byte[] itemSha256() { return itemSha256.clone(); }
    public MoneyAmount unitPrice() { return unitPrice; }
    public MoneyAmount lineTotal() { return lineTotal; }

    public boolean matchesBytes(byte[] bytes) {
        return MessageDigest.isEqual(itemSha256, SellPayloadCodec.sha256(bytes));
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof SellPreparedItem item
                && ordinal == item.ordinal
                && displaySlot == item.displaySlot
                && sourceSlot == item.sourceSlot
                && material == item.material
                && quantity == item.quantity
                && Arrays.equals(itemBytes, item.itemBytes)
                && Arrays.equals(itemSha256, item.itemSha256)
                && unitPrice.equals(item.unitPrice)
                && lineTotal.equals(item.lineTotal);
    }

    @Override
    public int hashCode() {
        int result = Objects.hash(ordinal, displaySlot, sourceSlot, material, quantity, unitPrice, lineTotal);
        result = 31 * result + Arrays.hashCode(itemBytes);
        result = 31 * result + Arrays.hashCode(itemSha256);
        return result;
    }
}
