package com.shotzok.challenges.persistence;

import com.shotzok.challenges.phase3.ChallengeClaimRequest;
import com.shotzok.challenges.phase3.ChallengeClaimAcknowledgement;
import com.shotzok.challenges.phase3.ChallengeCycleSnapshot;
import com.shotzok.challenges.phase3.ChallengeDecisionCredit;
import com.shotzok.challenges.phase3.ChallengeReceiptDisposition;
import com.shotzok.challenges.phase3.ChallengeSelectionEvent;
import com.shotzok.economy.sell.CompletedSellOutboxEvent;
import com.shotzok.economy.sell.CompletedSellReceipt;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.UUID;

final class ChallengePayloadCodec {
    private static final byte[] ZERO_HASH = new byte[32];

    byte[] receiptCanonical(CompletedSellReceipt receipt) {
        return encode(output -> {
            text(output, "ShotzokCore/completed-sell-receipt/v1");
            uuid(output, receipt.saleId());
            uuid(output, receipt.receiptId());
            uuid(output, receipt.playerId());
            output.writeLong(receipt.total().cents());
            text(output, receipt.priceCatalogFingerprint());
            bytes(output, receipt.itemManifestSha256());
            output.writeLong(receipt.completedAt().toEpochMilli());
            output.writeInt(receipt.lines().size());
            for (CompletedSellReceipt.Line line : receipt.lines()) {
                text(output, line.materialKey());
                output.writeLong(line.quantity());
                output.writeLong(line.subtotal().cents());
            }
        });
    }

    byte[] observationCanonical(CompletedSellOutboxEvent event) {
        CompletedSellReceipt receipt = event.receipt();
        return encode(output -> {
            text(output, "ShotzokCore/challenge-sell-observation/v1");
            output.writeLong(event.sequence());
            uuid(output, event.eventId());
            output.writeLong(receipt.sequence());
            uuid(output, receipt.saleId());
            uuid(output, receipt.receiptId());
            uuid(output, receipt.moneyOperationId());
            uuid(output, receipt.playerId());
            output.writeLong(receipt.total().cents());
            bytes(output, receipt.itemManifestSha256());
            text(output, receipt.priceCatalogFingerprint());
            output.writeLong(receipt.completedAt().toEpochMilli());
            bytes(output, receipt.receiptSha256());
            output.writeInt(receipt.lines().size());
            for (CompletedSellReceipt.Line line : receipt.lines()) {
                text(output, line.materialKey());
                output.writeLong(line.quantity());
                output.writeLong(line.subtotal().cents());
            }
        });
    }

    byte[] cycleCanonical(ChallengeCycleSnapshot cycle) {
        return encode(output -> {
            text(output, "ShotzokCore/challenge-cycle/v1");
            text(output, cycle.cycleId());
            output.writeLong(cycle.resetEpoch());
            output.writeLong(cycle.startInclusive().toEpochMilli());
            output.writeLong(cycle.endExclusive().toEpochMilli());
            bytes(output, cycle.policySha256());
            output.writeInt(cycle.definitions().size());
            for (var definition : cycle.definitions()) {
                text(output, definition.definitionId());
                output.writeLong(definition.targetCents());
                output.writeLong(definition.baseXp());
                output.writeInt(definition.materialKeys().size());
                for (String materialKey : definition.materialKeys()) {
                    text(output, materialKey);
                }
                bytes(output, definition.definitionSha256());
            }
        });
    }

    byte[] selectionCanonical(ChallengeSelectionEvent selection) {
        return encode(output -> {
            text(output, "ShotzokCore/challenge-selection/v1");
            uuid(output, selection.eventId());
            text(output, selection.cycleId());
            output.writeLong(selection.effectiveAt().toEpochMilli());
            bytes(output, selection.selectionSha256());
            output.writeInt(selection.activeDefinitionIds().size());
            for (String definitionId : selection.activeDefinitionIds()) {
                text(output, definitionId);
            }
        });
    }

    byte[] claimRequestCanonical(ChallengeClaimRequest request) {
        return encode(output -> {
            text(output, "ShotzokCore/challenge-xp-claim-request/v1");
            uuid(output, request.claimId());
            uuid(output, request.playerId());
            text(output, request.cycleId());
            text(output, request.definitionId());
            output.writeLong(request.adjustedXp());
            bytes(output, request.adjustmentSha256());
        });
    }

    byte[] claimAcknowledgementCanonical(ChallengeClaimAcknowledgement acknowledgement) {
        return encode(output -> {
            text(output, "ShotzokCore/challenge-xp-claim-ack/v1");
            uuid(output, acknowledgement.claimId());
            uuid(output, acknowledgement.awardOperationId());
            output.writeLong(acknowledgement.awardSequence());
            bytes(output, acknowledgement.awardChainSha256());
            bytes(output, acknowledgement.awardReceiptSha256());
        });
    }

    byte[] awardChainCanonical(
            ChallengeClaimRequest request,
            long claimedRun,
            long awardSequence,
            long baseXp,
            byte[] previousHash,
            byte[] requestHash
    ) {
        return encode(output -> {
            text(output, "ShotzokCore/challenge-xp-award-chain/v1");
            bytes(output, previousHash);
            output.writeLong(awardSequence);
            uuid(output, request.claimId());
            uuid(output, request.playerId());
            text(output, request.cycleId());
            text(output, request.definitionId());
            output.writeLong(claimedRun);
            output.writeLong(baseXp);
            output.writeLong(request.adjustedXp());
            bytes(output, requestHash);
        });
    }

    byte[] decisionCanonical(
            CompletedSellOutboxEvent event,
            byte[] observationHash,
            ChallengeReceiptDisposition disposition,
            String reasonCode,
            String cycleId,
            UUID selectionEventId,
            List<ChallengeDecisionCredit> credits
    ) {
        return encode(output -> {
            text(output, "ShotzokCore/challenge-sell-decision/v1");
            output.writeLong(event.sequence());
            uuid(output, event.eventId());
            bytes(output, observationHash);
            text(output, disposition.name());
            text(output, reasonCode);
            nullableText(output, cycleId);
            nullableUuid(output, selectionEventId);
            output.writeInt(credits.size());
            for (ChallengeDecisionCredit credit : credits) {
                text(output, credit.definitionId());
                output.writeLong(credit.creditedCents());
                output.writeLong(credit.earnedBeforeCents());
                output.writeLong(credit.earnedAfterCents());
            }
        });
    }

    byte[] sha256(byte[] value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable.", exception);
        }
    }

    byte[] zeroHash() {
        return ZERO_HASH.clone();
    }

    private byte[] encode(Writer writer) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (DataOutputStream output = new DataOutputStream(bytes)) {
                writer.write(output);
            }
            return bytes.toByteArray();
        } catch (IOException exception) {
            throw new IllegalStateException("Could not encode Challenge payload.", exception);
        }
    }

    private static void uuid(DataOutputStream output, UUID value) throws IOException {
        output.writeLong(value.getMostSignificantBits());
        output.writeLong(value.getLeastSignificantBits());
    }

    private static void nullableUuid(DataOutputStream output, UUID value) throws IOException {
        output.writeBoolean(value != null);
        if (value != null) {
            uuid(output, value);
        }
    }

    private static void text(DataOutputStream output, String value) throws IOException {
        byte[] encoded = value.getBytes(StandardCharsets.UTF_8);
        output.writeInt(encoded.length);
        output.write(encoded);
    }

    private static void nullableText(DataOutputStream output, String value) throws IOException {
        output.writeBoolean(value != null);
        if (value != null) {
            text(output, value);
        }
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
