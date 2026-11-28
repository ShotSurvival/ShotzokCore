package com.shotzok.advancementxp.data;

import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Durable proof for the last AdvancementXP award originating from the
 * Challenge claim saga.
 *
 * <p>The raw values are retained when an owner-edited or corrupt player file
 * cannot be validated. That lets ordinary AdvancementXP saves preserve the
 * evidence while the Challenge award path fails closed.</p>
 */
public final class ChallengeAwardProof {
    private static final String ZERO_HASH = "0".repeat(64);

    private final String sequenceValue;
    private final String chainSha256;
    private final String operationId;
    private final String receiptSha256;
    private final boolean valid;
    private final long sequence;

    private ChallengeAwardProof(
            String sequenceValue,
            String chainSha256,
            String operationId,
            String receiptSha256
    ) {
        this.sequenceValue = bounded(sequenceValue);
        this.chainSha256 = bounded(chainSha256).toLowerCase(Locale.ROOT);
        this.operationId = bounded(operationId).toLowerCase(Locale.ROOT);
        this.receiptSha256 = bounded(receiptSha256).toLowerCase(Locale.ROOT);

        long parsedSequence = -1L;
        boolean parsedValid = false;
        try {
            parsedSequence = Long.parseLong(this.sequenceValue);
            boolean hashesValid = hash(this.chainSha256)
                    && (parsedSequence == 0L
                    ? this.chainSha256.equals(ZERO_HASH)
                    : hash(this.receiptSha256));
            boolean identityValid = parsedSequence == 0L
                    ? this.operationId.isEmpty() && this.receiptSha256.isEmpty()
                    : uuid(this.operationId);
            parsedValid = parsedSequence >= 0L && hashesValid && identityValid;
        } catch (NumberFormatException ignored) {
            // The invalid raw evidence is deliberately retained.
        }
        this.sequence = parsedSequence;
        this.valid = parsedValid;
    }

    public static ChallengeAwardProof initial() {
        return new ChallengeAwardProof("0", ZERO_HASH, "", "");
    }

    public static ChallengeAwardProof stored(
            Object sequence,
            Object chainSha256,
            Object operationId,
            Object receiptSha256
    ) {
        return new ChallengeAwardProof(
                Objects.toString(sequence, ""),
                Objects.toString(chainSha256, ""),
                Objects.toString(operationId, ""),
                Objects.toString(receiptSha256, ""));
    }

    public static ChallengeAwardProof applied(
            long sequence,
            byte[] chainSha256,
            UUID operationId,
            byte[] receiptSha256
    ) {
        if (sequence <= 0L
                || chainSha256 == null
                || chainSha256.length != 32
                || operationId == null
                || receiptSha256 == null
                || receiptSha256.length != 32) {
            throw new IllegalArgumentException(
                    "Challenge award proof inputs are invalid.");
        }
        return new ChallengeAwardProof(
                Long.toString(sequence),
                HexFormat.of().formatHex(chainSha256),
                operationId.toString(),
                HexFormat.of().formatHex(receiptSha256));
    }

    public boolean valid() {
        return valid;
    }

    public long sequence() {
        requireValid();
        return sequence;
    }

    public byte[] chainSha256Bytes() {
        requireValid();
        return HexFormat.of().parseHex(chainSha256);
    }

    public Optional<UUID> operationId() {
        requireValid();
        return operationId.isEmpty()
                ? Optional.empty()
                : Optional.of(UUID.fromString(operationId));
    }

    public Optional<byte[]> receiptSha256Bytes() {
        requireValid();
        return receiptSha256.isEmpty()
                ? Optional.empty()
                : Optional.of(HexFormat.of().parseHex(receiptSha256));
    }

    public String storedSequence() {
        return sequenceValue;
    }

    public String storedChainSha256() {
        return chainSha256;
    }

    public String storedOperationId() {
        return operationId;
    }

    public String storedReceiptSha256() {
        return receiptSha256;
    }

    private void requireValid() {
        if (!valid) {
            throw new IllegalStateException(
                    "Stored Challenge XP award proof is invalid.");
        }
    }

    private static boolean hash(String value) {
        return value.matches("[0-9a-f]{64}");
    }

    private static boolean uuid(String value) {
        try {
            return UUID.fromString(value).toString().equals(value);
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    private static String bounded(String value) {
        String safe = value == null ? "" : value.trim();
        return safe.length() > 256 ? safe.substring(0, 256) : safe;
    }
}
