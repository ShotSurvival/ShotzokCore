package com.shotzok.freekeys;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FreeKeysStoreTest {
    @TempDir
    Path temporaryFolder;

    @Test
    void repeatedDurableSavesReplaceTheFileAndLeaveNoTempFiles() throws Exception {
        java.nio.file.Path target = temporaryFolder.resolve("data").resolve("free-keys.yml");
        FreeKeysStore store = new FreeKeysStore(target.toFile(), Logger.getLogger("FreeKeysStoreTest"));
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();

        assertTrue(store.save(new FreeKeysSnapshot(first, List.of(), List.of())));
        assertTrue(store.save(new FreeKeysSnapshot(second, List.of(), List.of())));

        String saved = java.nio.file.Files.readString(target);
        assertTrue(saved.contains(second.toString()) && !saved.contains(first.toString()));
        try (var files = java.nio.file.Files.list(target.getParent())) {
            assertEquals(List.of(target.getFileName().toString()),
                    files.map(path -> path.getFileName().toString()).toList());
        }
    }

    @Test
    void roundTripsCampaignsClaimsAndAltProtection() {
        FreeKeysStore store = new FreeKeysStore(
                temporaryFolder.resolve("free-keys.yml").toFile(),
                Logger.getLogger("FreeKeysStoreTest"));
        UUID campaignId = UUID.randomUUID();
        UUID groupId = UUID.randomUUID();
        UUID playerId = UUID.randomUUID();
        UUID altId = UUID.randomUUID();
        FreeKeysCampaign campaign = new FreeKeysCampaign(
                campaignId,
                "streamer_july",
                "Owner",
                1_000L,
                2_000L,
                3_000L,
                500L,
                "keys",
                FreeKeysEligibility.MAX_PLAYTIME,
                0L,
                3_600L,
                100,
                FreeKeysClaimFrequency.LIFETIME,
                0L);
        FreeKeysClaim claim = new FreeKeysClaim(
                UUID.randomUUID(),
                campaignId,
                playerId,
                "Player",
                groupId,
                Set.of(playerId, altId),
                2_100L,
                2_200L,
                120L,
                500L,
                FreeKeysClaim.Status.COMPLETED);

        assertTrue(store.save(new FreeKeysSnapshot(campaignId, List.of(campaign), List.of(claim))));
        FreeKeysSnapshot loaded = store.load();

        assertEquals(campaignId, loaded.currentCampaignId());
        assertEquals(List.of(campaign), loaded.campaigns());
        assertEquals(1, loaded.claims().size());
        assertEquals(Set.of(playerId, altId), loaded.claims().getFirst().blockedAccounts());
        assertEquals(FreeKeysClaim.Status.COMPLETED, loaded.claims().getFirst().status());
    }

    @Test
    void anUnparseableFileIsBackedUpAndNeverOverwritten() throws Exception {
        java.nio.file.Path target = temporaryFolder.resolve("data").resolve("free-keys.yml");
        java.nio.file.Files.createDirectories(target.getParent());
        byte[] original = "claims:\n  a: [unterminated\n    - {\n".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        java.nio.file.Files.write(target, original);
        FreeKeysStore store = new FreeKeysStore(target.toFile(), Logger.getLogger("FreeKeysStoreTest"));

        FreeKeysSnapshot loaded = store.load();

        assertTrue(store.unreadable());
        assertTrue(loaded.campaigns().isEmpty() && loaded.claims().isEmpty());
        assertFalse(store.save(new FreeKeysSnapshot(null, List.of(), List.of())));
        org.junit.jupiter.api.Assertions.assertArrayEquals(original, java.nio.file.Files.readAllBytes(target));
        try (var backups = java.nio.file.Files.list(target.getParent().resolve("backups"))) {
            List<java.nio.file.Path> copies = backups.toList();
            assertEquals(1, copies.size());
            org.junit.jupiter.api.Assertions.assertArrayEquals(original, java.nio.file.Files.readAllBytes(copies.getFirst()));
        }
    }

    @Test
    void anInvalidEntryFailsClosedInsteadOfBeingDroppedOnTheNextSave() throws Exception {
        java.nio.file.Path target = temporaryFolder.resolve("free-keys.yml");
        String contents = "claims:\n"
                + "  " + UUID.randomUUID() + ":\n"
                + "    campaign-id: not-a-uuid\n"
                + "    player-id: " + UUID.randomUUID() + "\n"
                + "    status: COMPLETED\n";
        java.nio.file.Files.writeString(target, contents);
        FreeKeysStore store = new FreeKeysStore(target.toFile(), Logger.getLogger("FreeKeysStoreTest"));

        store.load();

        assertTrue(store.unreadable());
        assertFalse(store.save(FreeKeysSnapshot.empty()));
        assertEquals(contents, java.nio.file.Files.readString(target));
    }

    @Test
    void aClaimCannotBeReservedWhileTheStoreRefusesToSave() throws Exception {
        java.nio.file.Path target = temporaryFolder.resolve("free-keys.yml");
        java.nio.file.Files.writeString(target, "current-campaign: [\n");
        FreeKeysStore store = new FreeKeysStore(target.toFile(), Logger.getLogger("FreeKeysStoreTest"));
        FreeKeysCampaignManager manager = new FreeKeysCampaignManager(store, Logger.getLogger("FreeKeysStoreTest"));
        FreeKeysCampaign campaign = new FreeKeysCampaign(
                UUID.randomUUID(), "blocked_campaign", "Owner", 500L, 500L, 100_000L,
                10L, "keys", FreeKeysEligibility.ALL_PLAYERS, 0L, 3_600L, 0,
                FreeKeysClaimFrequency.LIFETIME, 0L);

        assertEquals(FreeKeysCampaignManager.CreateResult.STORAGE_ERROR,
                manager.create(campaign, 1_000L));
    }
}
