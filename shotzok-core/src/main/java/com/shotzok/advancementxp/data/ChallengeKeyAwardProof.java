package com.shotzok.advancementxp.data;

import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Durable, fail-closed delivery proof for Challenge Key rewards. */
public final class ChallengeKeyAwardProof {
    public enum State { NONE, PENDING, APPLIED, INVALID }
    private static final String ZERO_HASH = "0".repeat(64);
    private final String sequenceValue;
    private final String chainSha256;
    private final String operationId;
    private final String receiptSha256;
    private final String stateValue;
    private final long sequence;
    private final State state;
    private final boolean valid;

    private ChallengeKeyAwardProof(String sequence, String chain, String operation,
                                   String receipt, String state) {
        this.sequenceValue = bounded(sequence);
        this.chainSha256 = bounded(chain).toLowerCase(Locale.ROOT);
        this.operationId = bounded(operation).toLowerCase(Locale.ROOT);
        this.receiptSha256 = bounded(receipt).toLowerCase(Locale.ROOT);
        this.stateValue = bounded(state).toUpperCase(Locale.ROOT);
        long parsed = -1L;
        State parsedState = State.INVALID;
        boolean parsedValid = false;
        try {
            parsed = Long.parseLong(this.sequenceValue);
            parsedState = State.valueOf(this.stateValue);
            if (parsedState == State.NONE) {
                parsedValid = parsed == 0L && this.chainSha256.equals(ZERO_HASH)
                        && this.operationId.isEmpty() && this.receiptSha256.isEmpty();
            } else if (parsedState == State.PENDING || parsedState == State.APPLIED) {
                parsedValid = parsed > 0L && hash(this.chainSha256)
                        && uuid(this.operationId) && hash(this.receiptSha256);
            }
        } catch (IllegalArgumentException ignored) {
            // Preserve raw evidence and fail closed.
        }
        this.sequence = parsed;
        this.state = parsedState;
        this.valid = parsedValid;
    }

    public static ChallengeKeyAwardProof initial() {
        return new ChallengeKeyAwardProof("0", ZERO_HASH, "", "", "NONE");
    }

    public static ChallengeKeyAwardProof stored(Object sequence, Object chain,
                                                 Object operation, Object receipt,
                                                 Object state) {
        return new ChallengeKeyAwardProof(Objects.toString(sequence, ""),
                Objects.toString(chain, ""), Objects.toString(operation, ""),
                Objects.toString(receipt, ""), Objects.toString(state, ""));
    }

    public static ChallengeKeyAwardProof pending(long sequence, byte[] chain,
                                                  UUID operation, byte[] receipt) {
        return create(sequence, chain, operation, receipt, State.PENDING);
    }

    public static ChallengeKeyAwardProof applied(long sequence, byte[] chain,
                                                  UUID operation, byte[] receipt) {
        return create(sequence, chain, operation, receipt, State.APPLIED);
    }

    private static ChallengeKeyAwardProof create(long sequence, byte[] chain,
                                                  UUID operation, byte[] receipt,
                                                  State state) {
        if (sequence <= 0L || chain == null || chain.length != 32
                || operation == null || receipt == null || receipt.length != 32) {
            throw new IllegalArgumentException("Challenge Key proof inputs are invalid.");
        }
        return new ChallengeKeyAwardProof(Long.toString(sequence),
                HexFormat.of().formatHex(chain), operation.toString(),
                HexFormat.of().formatHex(receipt), state.name());
    }

    public boolean valid() { return valid; }
    public State state() { requireValid(); return state; }
    public long sequence() { requireValid(); return sequence; }
    public byte[] chainSha256Bytes() { requireValid(); return HexFormat.of().parseHex(chainSha256); }
    public Optional<UUID> operationId() { requireValid(); return operationId.isEmpty() ? Optional.empty() : Optional.of(UUID.fromString(operationId)); }
    public Optional<byte[]> receiptSha256Bytes() { requireValid(); return receiptSha256.isEmpty() ? Optional.empty() : Optional.of(HexFormat.of().parseHex(receiptSha256)); }
    public String storedSequence() { return sequenceValue; }
    public String storedChainSha256() { return chainSha256; }
    public String storedOperationId() { return operationId; }
    public String storedReceiptSha256() { return receiptSha256; }
    public String storedState() { return stateValue; }
    private void requireValid() { if (!valid) throw new IllegalStateException("Stored Challenge Key award proof is invalid."); }
    private static boolean hash(String value) { return value.matches("[0-9a-f]{64}"); }
    private static boolean uuid(String value) { try { return UUID.fromString(value).toString().equals(value); } catch (IllegalArgumentException exception) { return false; } }
    private static String bounded(String value) { String safe = value == null ? "" : value.trim(); return safe.length() > 256 ? safe.substring(0, 256) : safe; }
}
