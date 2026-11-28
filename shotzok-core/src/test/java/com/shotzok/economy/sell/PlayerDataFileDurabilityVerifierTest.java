package com.shotzok.economy.sell;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PlayerDataFileDurabilityVerifierTest {
    @TempDir
    Path temporary;

    @Test
    void exactTypedBukkitMarkerIsAcceptedWithoutTrustingOtherNbt()
            throws Exception {
        UUID playerId = UUID.randomUUID();
        PlayerDataDurabilityVerifier.Marker marker = marker("ESCROWED");
        Path file = playerFile(playerId);
        writePlayerData(file, marker, false, false);

        assertTrue(PlayerDataFileDurabilityVerifier.hasExactMarker(file, marker));
    }

    @Test
    void auctionMarkerKeysAndPhaseAreVerifiedWithoutCollidingWithSell()
            throws Exception {
        byte[] manifest = new byte[32];
        java.util.Arrays.fill(manifest, (byte) 0x5A);
        PlayerDataDurabilityVerifier.Marker auction =
                new PlayerDataDurabilityVerifier.Marker(
                        UUID.randomUUID(),
                        "AUCTION_DELIVERED",
                        manifest,
                        "shotzokcore:auction_recovery_id",
                        "shotzokcore:auction_recovery_phase",
                        "shotzokcore:auction_recovery_manifest");
        Path file = playerFile(UUID.randomUUID());
        writePlayerData(file, auction, false, false);

        assertTrue(PlayerDataFileDurabilityVerifier.hasExactMarker(file, auction));
        assertFalse(PlayerDataFileDurabilityVerifier.hasExactMarker(
                file,
                marker("ESCROWED")));
    }

    @Test
    void staleWrongTypedAndDuplicateMarkersFailClosed() throws Exception {
        UUID playerId = UUID.randomUUID();
        PlayerDataDurabilityVerifier.Marker expected = marker("ESCROWED");
        Path stale = playerFile(playerId);
        writePlayerData(stale, marker("PLACEHOLDERS"), false, false);
        assertFalse(PlayerDataFileDurabilityVerifier.hasExactMarker(stale, expected));

        Path wrongType = temporary.resolve("wrong-type.dat");
        writePlayerData(wrongType, expected, true, false);
        assertFalse(PlayerDataFileDurabilityVerifier.hasExactMarker(
                wrongType,
                expected));

        Path duplicate = temporary.resolve("duplicate.dat");
        writePlayerData(duplicate, expected, false, true);
        assertFalse(PlayerDataFileDurabilityVerifier.hasExactMarker(
                duplicate,
                expected));
    }

    @Test
    void moneyShopMarkerUsesSeparateKeysAndExactDeliveryPhase() throws Exception {
        var marker = new PlayerDataDurabilityVerifier.Marker(UUID.randomUUID(), "MONEY_SHOP_DELIVERED", new byte[32],
                "shotzokcore:money_shop_delivery", "shotzokcore:money_shop_phase", "shotzokcore:money_shop_manifest");
        Path file = playerFile(UUID.randomUUID());
        writePlayerData(file, marker, false, false);
        assertTrue(PlayerDataFileDurabilityVerifier.hasExactMarker(file, marker));
        assertFalse(PlayerDataFileDurabilityVerifier.hasExactMarker(file, marker("ESCROWED")));
    }

    @Test
    void eventRestoreReceiptRequiresItsOwnExactIdentityAndPhase() throws Exception {
        var marker = new PlayerDataDurabilityVerifier.Marker(UUID.randomUUID(), "EVENT_RESTORED", new byte[32],
                "shotzokcore:event_restore_id", "shotzokcore:event_restore_phase", "shotzokcore:event_restore_hash");
        Path file = playerFile(UUID.randomUUID());
        writePlayerData(file, marker, false, false);
        assertTrue(PlayerDataFileDurabilityVerifier.hasExactMarker(file, marker));
        var laterRestore = new PlayerDataDurabilityVerifier.Marker(UUID.randomUUID(), "EVENT_RESTORED", new byte[32],
                marker.identityKey(), marker.phaseKey(), marker.manifestKey());
        assertFalse(PlayerDataFileDurabilityVerifier.hasExactMarker(file, laterRestore));
        assertFalse(PlayerDataFileDurabilityVerifier.hasExactMarker(file, marker("RETURNED")));
    }

    @Test
    void swallowedSaveFailureCannotProduceDurabilityAcknowledgement()
            throws Exception {
        UUID playerId = UUID.randomUUID();
        PlayerDataDurabilityVerifier.Marker expected = marker("RETURNED");
        Path file = playerFile(playerId);
        writePlayerData(file, marker("ESCROWED"), false, false);
        PlayerDataFileDurabilityVerifier verifier =
                new PlayerDataFileDurabilityVerifier(
                        temporary,
                        temporary.resolve("world").resolve("playerdata"),
                        8,
                        Logger.getAnonymousLogger());
        try {
            PlayerDataDurabilityVerifier.Result stale = verifier
                    .verify(playerId, expected)
                    .get(2L, TimeUnit.SECONDS);
            assertEquals(
                    PlayerDataDurabilityVerifier.Status.NOT_DURABLE,
                    stale.status());

            writePlayerData(file, expected, false, false);
            PlayerDataDurabilityVerifier.Result durable = verifier
                    .verify(playerId, expected)
                    .get(2L, TimeUnit.SECONDS);
            assertEquals(
                    PlayerDataDurabilityVerifier.Status.VERIFIED,
                    durable.status());
        } finally {
            PlayerDataDurabilityVerifier.ShutdownResult shutdown =
                    verifier.shutdown((int) Duration.ofSeconds(2L).toMillis());
            assertTrue(shutdown.clean());
            assertEquals(0, shutdown.abandonedTasks());
        }
    }

    private Path playerFile(UUID playerId) throws IOException {
        Path world = temporary.resolve("world");
        Path data = world.resolve("playerdata");
        Files.createDirectories(data);
        return data.resolve(playerId + ".dat");
    }

    private PlayerDataDurabilityVerifier.Marker marker(String phase) {
        byte[] manifest = new byte[32];
        for (int index = 0; index < manifest.length; index++) {
            manifest[index] = (byte) (index * 7 + phase.length());
        }
        return new PlayerDataDurabilityVerifier.Marker(
                UUID.nameUUIDFromBytes(phase.getBytes(java.nio.charset.StandardCharsets.US_ASCII)),
                phase,
                manifest);
    }

    private void writePlayerData(
            Path file,
            PlayerDataDurabilityVerifier.Marker marker,
            boolean wrongSaleType,
            boolean duplicateSale
    ) throws IOException {
        Files.createDirectories(file.getParent());
        try (DataOutputStream output = new DataOutputStream(
                new GZIPOutputStream(Files.newOutputStream(file)))) {
            output.writeByte(10);
            output.writeUTF("");

            output.writeByte(9);
            output.writeUTF("Inventory");
            output.writeByte(10);
            output.writeInt(0);

            output.writeByte(10);
            output.writeUTF("BukkitValues");
            writeSale(output, marker, wrongSaleType);
            if (duplicateSale) {
                writeSale(output, marker, false);
            }
            output.writeByte(8);
            output.writeUTF(marker.phaseKey());
            output.writeUTF(marker.phase());
            output.writeByte(7);
            output.writeUTF(marker.manifestKey());
            byte[] manifest = marker.manifestSha256();
            output.writeInt(manifest.length);
            output.write(manifest);
            output.writeByte(0);

            output.writeByte(0);
        }
    }

    private void writeSale(
            DataOutputStream output,
            PlayerDataDurabilityVerifier.Marker marker,
            boolean wrongType
    ) throws IOException {
        output.writeByte(wrongType ? 3 : 8);
        output.writeUTF(marker.identityKey());
        if (wrongType) {
            output.writeInt(42);
        } else {
            output.writeUTF(marker.saleId().toString());
        }
    }
}
