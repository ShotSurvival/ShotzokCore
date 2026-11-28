package com.shotzok.economy.sell;

import com.shotzok.economy.money.MoneyAmount;
import java.time.Instant;
import java.util.List;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

public record CompletedSellReceipt(
        long sequence,
        UUID saleId,
        UUID receiptId,
        UUID moneyOperationId,
        UUID playerId,
        MoneyAmount total,
        List<Line> lines,
        byte[] itemManifestSha256,
        String priceCatalogFingerprint,
        Instant completedAt,
        byte[] receiptSha256
) {
    public CompletedSellReceipt {
        if (sequence <= 0L) {
            throw new IllegalArgumentException("Completed sell receipt sequence must be positive.");
        }
        Objects.requireNonNull(saleId, "saleId");
        Objects.requireNonNull(receiptId, "receiptId");
        Objects.requireNonNull(moneyOperationId, "moneyOperationId");
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(total, "total");
        if (!total.isPositive()) {
            throw new IllegalArgumentException("Completed sell total must be positive.");
        }
        lines = List.copyOf(Objects.requireNonNull(lines, "lines"));
        if (lines.isEmpty()) {
            throw new IllegalArgumentException("Completed sell receipt must contain item lines.");
        }
        if (priceCatalogFingerprint == null
                || !priceCatalogFingerprint.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Completed sell catalogue fingerprint is invalid.");
        }
        itemManifestSha256 =
                Objects.requireNonNull(itemManifestSha256, "itemManifestSha256").clone();
        if (itemManifestSha256.length != 32) {
            throw new IllegalArgumentException("Completed sell item manifest hash must be SHA-256.");
        }
        Objects.requireNonNull(completedAt, "completedAt");
        if (completedAt.isBefore(Instant.EPOCH)) {
            throw new IllegalArgumentException("Completed sell timestamp is invalid.");
        }
        receiptSha256 = Objects.requireNonNull(receiptSha256, "receiptSha256").clone();
        if (receiptSha256.length != 32) {
            throw new IllegalArgumentException("Completed sell receipt hash must be SHA-256.");
        }

        Set<String> materials = new HashSet<>();
        String previous = null;
        long subtotalCents = 0L;
        for (Line line : lines) {
            if (!materials.add(line.materialKey())
                    || (previous != null && previous.compareTo(line.materialKey()) >= 0)) {
                throw new IllegalArgumentException(
                        "Completed sell receipt lines must be unique and canonically ordered.");
            }
            previous = line.materialKey();
            subtotalCents = Math.addExact(subtotalCents, line.subtotal().cents());
        }
        if (subtotalCents != total.cents()) {
            throw new IllegalArgumentException(
                    "Completed sell receipt lines do not equal the exact total.");
        }
    }

    @Override public byte[] itemManifestSha256() { return itemManifestSha256.clone(); }

    @Override public byte[] receiptSha256() { return receiptSha256.clone(); }

    public record Line(String materialKey, long quantity, MoneyAmount subtotal) {
        public Line {
            if (materialKey == null
                    || !materialKey.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")
                    || quantity <= 0L) {
                throw new IllegalArgumentException("Invalid completed sell line.");
            }
            if (!Objects.requireNonNull(subtotal, "subtotal").isPositive()) {
                throw new IllegalArgumentException("Completed sell line subtotal must be positive.");
            }
        }
    }
}
