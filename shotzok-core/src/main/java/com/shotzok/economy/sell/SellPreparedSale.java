package com.shotzok.economy.sell;

import com.shotzok.economy.money.MoneyAmount;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

public final class SellPreparedSale {
    public static final int MAXIMUM_ITEMS = 53;
    public static final int MAXIMUM_NATIVE_ITEMS = 45;
    public static final int MAXIMUM_AGGREGATE_BYTES = 4 * 1_048_576;

    private final UUID saleId;
    private final UUID receiptId;
    private final UUID eventId;
    private final UUID playerId;
    private final String priceCatalogFingerprint;
    private final List<SellPreparedItem> items;
    private final MoneyAmount total;
    private final int totalQuantity;
    private final byte[] requestSha256;
    private final byte[] itemManifestSha256;

    public SellPreparedSale(
            UUID saleId,
            UUID receiptId,
            UUID eventId,
            UUID playerId,
            String priceCatalogFingerprint,
            List<SellPreparedItem> items
    ) {
        this.saleId = Objects.requireNonNull(saleId, "saleId");
        this.receiptId = Objects.requireNonNull(receiptId, "receiptId");
        this.eventId = Objects.requireNonNull(eventId, "eventId");
        this.playerId = Objects.requireNonNull(playerId, "playerId");
        this.priceCatalogFingerprint = Objects.requireNonNull(priceCatalogFingerprint, "priceCatalogFingerprint");
        if (!priceCatalogFingerprint.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Sell price catalogue fingerprint is invalid.");
        }
        this.items = List.copyOf(Objects.requireNonNull(items, "items"));
        if (this.items.isEmpty() || this.items.size() > MAXIMUM_ITEMS) {
            throw new IllegalArgumentException("Sell item count is invalid.");
        }
        boolean playerSources = this.items.getFirst().hasPlayerSourceSlot();
        if (!playerSources && this.items.size() > MAXIMUM_NATIVE_ITEMS) {
            throw new IllegalArgumentException("Native sell item count is invalid.");
        }
        Set<Integer> displaySlots = new HashSet<>();
        Set<Integer> sourceSlots = new HashSet<>();
        long cents = 0L;
        int quantity = 0;
        int bytes = 0;
        for (int index = 0; index < this.items.size(); index++) {
            SellPreparedItem item = this.items.get(index);
            if (item.ordinal() != index
                    || !displaySlots.add(item.displaySlot())
                    || item.hasPlayerSourceSlot() != playerSources
                    || (playerSources && !sourceSlots.add(item.sourceSlot()))) {
                throw new IllegalArgumentException("Sell items are not canonical or have duplicate slots.");
            }
            cents = Math.addExact(cents, item.lineTotal().cents());
            quantity = Math.addExact(quantity, item.quantity());
            bytes = Math.addExact(bytes, item.itemBytes().length);
        }
        if (cents <= 0L || quantity > 4096 || bytes > MAXIMUM_AGGREGATE_BYTES) {
            throw new IllegalArgumentException("Sell totals exceed safe bounds.");
        }
        this.total = MoneyAmount.ofCents(cents);
        this.totalQuantity = quantity;
        this.itemManifestSha256 = SellPayloadCodec.itemManifest(this.items);
        this.requestSha256 = SellPayloadCodec.request(this);
    }

    public UUID saleId() { return saleId; }
    public UUID receiptId() { return receiptId; }
    public UUID eventId() { return eventId; }
    public UUID moneyOperationId() { return saleId; }
    public UUID playerId() { return playerId; }
    public String priceCatalogFingerprint() { return priceCatalogFingerprint; }
    public List<SellPreparedItem> items() { return items; }
    public MoneyAmount total() { return total; }
    public int totalQuantity() { return totalQuantity; }
    public byte[] requestSha256() { return requestSha256.clone(); }
    public byte[] itemManifestSha256() { return itemManifestSha256.clone(); }
}
