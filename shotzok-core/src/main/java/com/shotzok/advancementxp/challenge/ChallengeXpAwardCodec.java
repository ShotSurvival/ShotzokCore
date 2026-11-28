package com.shotzok.advancementxp.challenge;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.UUID;

public final class ChallengeXpAwardCodec {
    private ChallengeXpAwardCodec() {
    }

    public static byte[] receipt(
            ChallengeXpAwardRequest request,
            int level,
            long xp,
            int rebirths
    ) {
        if (level < 1 || xp < 0L || rebirths < 0) {
            throw new IllegalArgumentException(
                    "Invalid post-award AdvancementXP state.");
        }
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (DataOutputStream output = new DataOutputStream(bytes)) {
                text(output, "ShotzokCore/challenge-xp-award-receipt/v1");
                uuid(output, request.operationId());
                uuid(output, request.playerId());
                output.writeLong(request.awardSequence());
                output.write(request.previousChainSha256());
                output.write(request.awardChainSha256());
                output.writeLong(request.adjustedXp());
                output.writeInt(level);
                output.writeLong(xp);
                output.writeInt(rebirths);
            }
            return sha256(bytes.toByteArray());
        } catch (IOException exception) {
            throw new IllegalStateException(
                    "Could not encode Challenge XP award receipt.",
                    exception);
        }
    }

    public static byte[] keyReceipt(ChallengeXpAwardRequest request) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (DataOutputStream output = new DataOutputStream(bytes)) {
                text(output, "ShotzokCore/challenge-key-award-receipt/v1");
                uuid(output, request.operationId());
                uuid(output, request.playerId());
                output.writeLong(request.awardSequence());
                output.write(request.previousChainSha256());
                output.write(request.awardChainSha256());
                output.writeLong(request.adjustedXp());
            }
            return sha256(bytes.toByteArray());
        } catch (IOException exception) {
            throw new IllegalStateException(
                    "Could not encode Challenge Key award receipt.", exception);
        }
    }

    private static void uuid(DataOutputStream output, UUID value)
            throws IOException {
        output.writeLong(value.getMostSignificantBits());
        output.writeLong(value.getLeastSignificantBits());
    }

    private static void text(DataOutputStream output, String value)
            throws IOException {
        byte[] encoded = value.getBytes(StandardCharsets.UTF_8);
        output.writeInt(encoded.length);
        output.write(encoded);
    }

    private static byte[] sha256(byte[] value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable.", exception);
        }
    }
}
