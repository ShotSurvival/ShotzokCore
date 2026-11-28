package com.shotzok.economy.sell;

import java.security.MessageDigest;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Durable inventory boundary for a vanilla-behaving sell chest. */
public record NativeSellSessionSnapshot(
        UUID sessionId,
        UUID playerId,
        NativeSellSessionState state,
        int revision,
        byte[] baselineBytes,
        byte[] baselineSha256,
        byte[] postInventoryBytes,
        byte[] postInventorySha256,
        UUID saleId,
        Instant createdAt,
        String failureCode
) {
    public NativeSellSessionSnapshot {
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(createdAt, "createdAt");
        baselineBytes = Objects.requireNonNull(baselineBytes, "baselineBytes").clone();
        baselineSha256 = Objects.requireNonNull(baselineSha256, "baselineSha256").clone();
        postInventoryBytes = postInventoryBytes == null ? null : postInventoryBytes.clone();
        postInventorySha256 = postInventorySha256 == null ? null : postInventorySha256.clone();
        failureCode = failureCode == null ? "" : failureCode;
        if (revision < 0 || baselineBytes.length == 0
                || baselineBytes.length > SellInventorySnapshot.MAXIMUM_ENCODED_BYTES
                || baselineSha256.length != 32
                || !MessageDigest.isEqual(
                baselineSha256, SellPayloadCodec.sha256(baselineBytes))) {
            throw new IllegalArgumentException("Invalid native sell baseline.");
        }
        boolean prepared = state == NativeSellSessionState.PREPARED;
        if ((saleId == null) != (postInventoryBytes == null)
                || (saleId == null) != (postInventorySha256 == null)
                || (prepared && saleId == null)) {
            throw new IllegalArgumentException("Invalid native sell linkage.");
        }
        if (postInventoryBytes != null
                && (postInventoryBytes.length == 0
                || postInventoryBytes.length > SellInventorySnapshot.MAXIMUM_ENCODED_BYTES
                || postInventorySha256.length != 32
                || !MessageDigest.isEqual(
                postInventorySha256,
                SellPayloadCodec.sha256(postInventoryBytes)))) {
            throw new IllegalArgumentException("Invalid native sell post-inventory.");
        }
    }

    @Override public byte[] baselineBytes() { return baselineBytes.clone(); }
    @Override public byte[] baselineSha256() { return baselineSha256.clone(); }
    @Override public byte[] postInventoryBytes() {
        return postInventoryBytes == null ? null : postInventoryBytes.clone();
    }
    @Override public byte[] postInventorySha256() {
        return postInventorySha256 == null ? null : postInventorySha256.clone();
    }
}
