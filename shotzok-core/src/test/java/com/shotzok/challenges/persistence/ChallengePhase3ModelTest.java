package com.shotzok.challenges.persistence;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.challenges.phase3.ChallengeProgressSnapshot;
import com.shotzok.challenges.phase3.ChallengeSellDefinition;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.sell.CompletedSellReceipt;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

final class ChallengePhase3ModelTest {
    @Test
    void definitionRequiresCanonicalUniqueMaterialKeys() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new ChallengeSellDefinition(
                        "sell-stone",
                        100L,
                        10L,
                        List.of("minecraft:stone", "minecraft:dirt"),
                        hash(1)));
        assertThrows(
                IllegalArgumentException.class,
                () -> new ChallengeSellDefinition(
                        "sell-stone",
                        100L,
                        10L,
                        List.of("minecraft:stone", "minecraft:stone"),
                        hash(1)));
    }

    @Test
    void sourceReceiptDefensivelyCopiesBothSecurityHashes() {
        byte[] manifest = hash(2);
        byte[] receiptHash = hash(3);
        CompletedSellReceipt receipt = new CompletedSellReceipt(
                1L,
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                MoneyAmount.ofCents(100L),
                List.of(new CompletedSellReceipt.Line(
                        "minecraft:stone",
                        1L,
                        MoneyAmount.ofCents(100L))),
                manifest,
                "ab".repeat(32),
                Instant.EPOCH,
                receiptHash);
        manifest[0] ^= 1;
        receiptHash[0] ^= 1;
        assertArrayEquals(hash(2), receipt.itemManifestSha256());
        assertArrayEquals(hash(3), receipt.receiptSha256());
        byte[] exposedManifest = receipt.itemManifestSha256();
        exposedManifest[0] ^= 1;
        assertArrayEquals(hash(2), receipt.itemManifestSha256());
    }

    @Test
    void progressReadinessUsesClaimableRunsNotOnlyDisplayedRemainder() {
        ChallengeProgressSnapshot progress = new ChallengeProgressSnapshot(
                UUID.randomUUID(),
                "daily-2026-07-30",
                "sell-stone",
                250L,
                100L,
                100L,
                0L,
                2L,
                false,
                1L);
        assertTrue(progress.ready());
    }

    private static byte[] hash(int value) {
        byte[] hash = new byte[32];
        Arrays.fill(hash, (byte) value);
        return hash;
    }
}
