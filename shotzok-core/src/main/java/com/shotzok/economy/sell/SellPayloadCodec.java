package com.shotzok.economy.sell;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;

public final class SellPayloadCodec {
    private SellPayloadCodec() {
    }

    public static byte[] request(SellPreparedSale sale) {
        return digest(output -> {
            text(output, "ShotzokCore/sell-request/v1");
            uuid(output, sale.saleId());
            uuid(output, sale.receiptId());
            uuid(output, sale.eventId());
            uuid(output, sale.playerId());
            text(output, sale.priceCatalogFingerprint());
            output.writeLong(sale.total().cents());
            bytes(output, sale.itemManifestSha256());
        });
    }

    public static byte[] itemManifest(List<SellPreparedItem> items) {
        return digest(output -> {
            text(output, "ShotzokCore/sell-items/v1");
            output.writeInt(items.size());
            for (SellPreparedItem item : items) {
                output.writeInt(item.ordinal());
                output.writeInt(item.displaySlot());
                output.writeInt(item.sourceSlot());
                text(output, item.material().getKey().toString());
                output.writeInt(item.quantity());
                bytes(output, item.itemSha256());
                output.writeLong(item.unitPrice().cents());
                output.writeLong(item.lineTotal().cents());
            }
        });
    }

    public static byte[] receiptCanonical(SellSagaSnapshot saga, long completedAtMillis) {
        Map<String, long[]> aggregated = new TreeMap<>();
        for (SellPreparedItem item : saga.items()) {
            long[] values = aggregated.computeIfAbsent(
                    item.material().getKey().toString(),
                    ignored -> new long[] {0L, 0L});
            values[0] = Math.addExact(values[0], item.quantity());
            values[1] = Math.addExact(values[1], item.lineTotal().cents());
        }
        return encode(output -> {
            text(output, "ShotzokCore/completed-sell-receipt/v1");
            uuid(output, saga.saleId());
            uuid(output, saga.receiptId());
            uuid(output, saga.playerId());
            output.writeLong(saga.total().cents());
            text(output, saga.priceCatalogFingerprint());
            bytes(output, saga.itemManifestSha256());
            output.writeLong(completedAtMillis);
            output.writeInt(aggregated.size());
            for (Map.Entry<String, long[]> entry : aggregated.entrySet()) {
                text(output, entry.getKey());
                output.writeLong(entry.getValue()[0]);
                output.writeLong(entry.getValue()[1]);
            }
        });
    }

    public static byte[] recoveryProof(
            UUID saleId,
            byte[] itemManifestSha256,
            String phase
    ) {
        Objects.requireNonNull(saleId, "saleId");
        byte[] manifest = Objects.requireNonNull(
                itemManifestSha256,
                "itemManifestSha256").clone();
        if (manifest.length != 32
                || (!"ESCROWED".equals(phase) && !"RETURNED".equals(phase))) {
            throw new IllegalArgumentException("Sell recovery proof inputs are invalid.");
        }
        byte[] phaseBytes = phase.getBytes(StandardCharsets.US_ASCII);
        ByteBuffer buffer = ByteBuffer.allocate(16 + manifest.length + phaseBytes.length);
        buffer.putLong(saleId.getMostSignificantBits());
        buffer.putLong(saleId.getLeastSignificantBits());
        buffer.put(manifest);
        buffer.put(phaseBytes);
        return sha256(buffer.array());
    }

    public static byte[] sha256(byte[] value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable.", exception);
        }
    }

    public static String hex(byte[] value) {
        return HexFormat.of().formatHex(value);
    }

    private static byte[] digest(Writer writer) {
        return sha256(encode(writer));
    }

    private static byte[] encode(Writer writer) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (DataOutputStream output = new DataOutputStream(bytes)) {
                writer.write(output);
            }
            return bytes.toByteArray();
        } catch (IOException exception) {
            throw new IllegalStateException("Could not encode sell payload.", exception);
        }
    }

    private static void uuid(DataOutputStream output, java.util.UUID value) throws IOException {
        output.writeLong(value.getMostSignificantBits());
        output.writeLong(value.getLeastSignificantBits());
    }

    private static void text(DataOutputStream output, String value) throws IOException {
        byte[] encoded = value.getBytes(StandardCharsets.UTF_8);
        output.writeInt(encoded.length);
        output.write(encoded);
    }

    private static void bytes(DataOutputStream output, byte[] value) throws IOException {
        output.writeInt(value.length);
        output.write(value);
    }

    @FunctionalInterface
    private interface Writer {
        void write(DataOutputStream output) throws IOException;
    }
}
