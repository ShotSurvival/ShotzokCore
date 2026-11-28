package com.shotzok.advancementxp.data;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Durable, player-bound proof of the most recent cross-store Challenge reset.
 *
 * <p>Invalid owner-edited/corrupt raw values are preserved so ordinary player
 * data saves cannot silently erase the evidence. The Challenge reset path
 * fails closed until an operator repairs the file.</p>
 */
public final class ChallengeResetProof {
    private final String operationId;
    private final String playerId;
    private final boolean valid;

    private ChallengeResetProof(String operationId, String playerId) {
        this.operationId = bounded(operationId);
        this.playerId = bounded(playerId);
        this.valid = (this.operationId.isEmpty() && this.playerId.isEmpty())
                || (uuid(this.operationId) && uuid(this.playerId));
    }

    public static ChallengeResetProof initial() {
        return new ChallengeResetProof("", "");
    }

    public static ChallengeResetProof stored(
            Object operationId,
            Object playerId
    ) {
        return new ChallengeResetProof(
                Objects.toString(operationId, ""),
                Objects.toString(playerId, ""));
    }

    public static ChallengeResetProof applied(
            UUID operationId,
            UUID playerId
    ) {
        return new ChallengeResetProof(
                Objects.requireNonNull(operationId, "operationId").toString(),
                Objects.requireNonNull(playerId, "playerId").toString());
    }

    public boolean validFor(UUID expectedPlayerId) {
        Objects.requireNonNull(expectedPlayerId, "expectedPlayerId");
        return valid && (playerId.isEmpty()
                || playerId.equals(expectedPlayerId.toString()));
    }

    public boolean matches(UUID expectedOperationId, UUID expectedPlayerId) {
        Objects.requireNonNull(expectedOperationId, "expectedOperationId");
        return validFor(expectedPlayerId)
                && operationId.equals(expectedOperationId.toString())
                && playerId.equals(expectedPlayerId.toString());
    }

    public Optional<UUID> operationId() {
        requireValid();
        return operationId.isEmpty()
                ? Optional.empty()
                : Optional.of(UUID.fromString(operationId));
    }

    public String storedOperationId() {
        return operationId;
    }

    public String storedPlayerId() {
        return playerId;
    }

    private void requireValid() {
        if (!valid) {
            throw new IllegalStateException(
                    "Stored Challenge reset proof is invalid.");
        }
    }

    private static boolean uuid(String value) {
        try {
            return UUID.fromString(value).toString().equals(value);
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    private static String bounded(String value) {
        String safe = value == null ? "" : value.trim().toLowerCase(
                java.util.Locale.ROOT);
        return safe.length() > 256 ? safe.substring(0, 256) : safe;
    }
}
