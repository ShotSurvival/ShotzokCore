package com.shotzok.economy.sell;

import com.shotzok.economy.money.MoneyAmount;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

public record SellSagaSnapshot(
        UUID saleId,
        UUID receiptId,
        UUID eventId,
        UUID playerId,
        SellSagaState state,
        int revision,
        String priceCatalogFingerprint,
        byte[] requestSha256,
        byte[] itemManifestSha256,
        MoneyAmount total,
        List<SellPreparedItem> items,
        Instant createdAt,
        String failureCode
) {
    public SellSagaSnapshot {
        Objects.requireNonNull(saleId, "saleId");
        Objects.requireNonNull(receiptId, "receiptId");
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(priceCatalogFingerprint, "priceCatalogFingerprint");
        requestSha256 = Objects.requireNonNull(requestSha256, "requestSha256").clone();
        itemManifestSha256 = Objects.requireNonNull(itemManifestSha256, "itemManifestSha256").clone();
        Objects.requireNonNull(total, "total");
        items = List.copyOf(Objects.requireNonNull(items, "items"));
        Objects.requireNonNull(createdAt, "createdAt");
        failureCode = failureCode == null ? "" : failureCode;
    }

    @Override public byte[] requestSha256() { return requestSha256.clone(); }
    @Override public byte[] itemManifestSha256() { return itemManifestSha256.clone(); }
}
