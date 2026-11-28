package com.shotzok.challenges;

import com.shotzok.challenges.phase3.ChallengeCycleSnapshot;
import com.shotzok.challenges.phase3.ChallengeSelectionEvent;
import com.shotzok.challenges.phase3.ChallengeSellDefinition;
import com.shotzok.challenges.sell.SellChallengeConfig;
import com.shotzok.challenges.sell.SellChallengeDefinition;
import com.shotzok.challenges.sell.SellChallengeSchedule;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.Instant;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

final class ChallengeRuntimeCodec {
    private ChallengeRuntimeCodec() {
    }

    static ChallengeCycleSnapshot cycle(
            SellChallengeConfig config,
            SellChallengeSchedule.Cycle cycle
    ) {
        List<ChallengeSellDefinition> definitions = config.definitions()
                .stream()
                .sorted(Comparator.comparing(SellChallengeDefinition::id))
                .map(definition -> new ChallengeSellDefinition(
                        definition.id(),
                        definition.target().cents(),
                        definition.baseXp(),
                        definition.sellMaterials().stream()
                                .map(material ->
                                        material.getKey().toString())
                                .sorted()
                                .toList(),
                        HexFormat.of().parseHex(
                                definition.fingerprint())))
                .toList();
        return new ChallengeCycleSnapshot(
                cycle.id(),
                LocalDate.parse(cycle.id()).toEpochDay(),
                cycle.start(),
                cycle.end(),
                HexFormat.of().parseHex(config.fingerprint()),
                definitions);
    }

    static ChallengeSelectionEvent selection(
            String cycleId,
            Instant effectiveAt,
            List<String> definitionIds
    ) {
        List<String> canonicalIds = definitionIds.stream()
                .sorted()
                .toList();
        byte[] canonical = encode(output -> {
            text(output, "ShotzokCore/challenge-selection-request/v1");
            text(output, cycleId);
            output.writeLong(effectiveAt.toEpochMilli());
            output.writeInt(canonicalIds.size());
            for (String id : canonicalIds) {
                text(output, id);
            }
        });
        byte[] hash = sha256(canonical);
        return new ChallengeSelectionEvent(
                uuid(hash),
                cycleId,
                effectiveAt,
                canonicalIds,
                hash);
    }

    static UUID claimId(
            UUID playerId,
            String cycleId,
            String definitionId,
            long claimedRun
    ) {
        if (claimedRun <= 0L) {
            throw new IllegalArgumentException(
                    "Challenge claimed run must be positive.");
        }
        return uuid(sha256(encode(output -> {
            text(output, "ShotzokCore/challenge-claim-id/v1");
            uuid(output, playerId);
            text(output, cycleId);
            text(output, definitionId);
            output.writeLong(claimedRun);
        })));
    }

    static byte[] adjustment(
            UUID playerId,
            String cycleId,
            String definitionId,
            long claimedRun,
            long baseXp,
            long adjustedXp
    ) {
        return sha256(encode(output -> {
            text(output, "ShotzokCore/challenge-xp-adjustment/v1");
            uuid(output, playerId);
            text(output, cycleId);
            text(output, definitionId);
            output.writeLong(claimedRun);
            output.writeLong(baseXp);
            output.writeLong(adjustedXp);
        }));
    }

    private static UUID uuid(byte[] hash) {
        byte[] value = java.util.Arrays.copyOf(hash, 16);
        value[6] = (byte) ((value[6] & 0x0f) | 0x50);
        value[8] = (byte) ((value[8] & 0x3f) | 0x80);
        ByteBuffer buffer = ByteBuffer.wrap(value);
        return new UUID(buffer.getLong(), buffer.getLong());
    }

    private static byte[] sha256(byte[] value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable.", exception);
        }
    }

    private static byte[] encode(Writer writer) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (DataOutputStream output = new DataOutputStream(bytes)) {
                writer.write(output);
            }
            return bytes.toByteArray();
        } catch (IOException exception) {
            throw new IllegalStateException(
                    "Could not encode Challenge runtime payload.",
                    exception);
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

    @FunctionalInterface
    private interface Writer {
        void write(DataOutputStream output) throws IOException;
    }
}
