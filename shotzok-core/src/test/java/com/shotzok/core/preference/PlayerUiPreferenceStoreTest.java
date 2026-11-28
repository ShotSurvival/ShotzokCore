package com.shotzok.core.preference;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlayerUiPreferenceStoreTest {
    private enum Sort { LOWEST_PRICE, HIGHEST_PRICE, RECENTLY_LISTED }

    private enum OtherSort { BY_NAME }

    @TempDir
    Path temporaryDirectory;

    private PlayerUiPreferenceStore store(String name) {
        return new PlayerUiPreferenceStore(
                temporaryDirectory.resolve("data").resolve(name),
                Logger.getLogger("PlayerUiPreferenceStoreTest"));
    }

    @Test
    void aStoredPreferenceSurvivesAReload() {
        UUID player = UUID.randomUUID();
        PlayerUiPreferenceStore first = store("ui.yml");
        first.load();
        assertTrue(first.get("auction-sort", player, Sort.class).isEmpty());

        first.set("auction-sort", player, Sort.HIGHEST_PRICE);
        first.flush();

        PlayerUiPreferenceStore reopened = store("ui.yml");
        reopened.load();
        assertEquals(
                Sort.HIGHEST_PRICE,
                reopened.get("auction-sort", player, Sort.class).orElseThrow());
    }

    @Test
    void namespacesAndPlayersDoNotCollide() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        PlayerUiPreferenceStore store = store("ui.yml");
        store.load();

        store.set("auction-sort", first, Sort.LOWEST_PRICE);
        store.set("bounty-sort", first, OtherSort.BY_NAME);
        store.set("auction-sort", second, Sort.RECENTLY_LISTED);
        store.flush();

        PlayerUiPreferenceStore reopened = store("ui.yml");
        reopened.load();
        assertEquals(Sort.LOWEST_PRICE,
                reopened.get("auction-sort", first, Sort.class).orElseThrow());
        assertEquals(OtherSort.BY_NAME,
                reopened.get("bounty-sort", first, OtherSort.class).orElseThrow());
        assertEquals(Sort.RECENTLY_LISTED,
                reopened.get("auction-sort", second, Sort.class).orElseThrow());
        assertTrue(reopened.get("bounty-sort", second, OtherSort.class).isEmpty());
    }

    @Test
    void anUnknownOrMalformedValueFallsBackInsteadOfThrowing() throws Exception {
        UUID player = UUID.randomUUID();
        Path file = temporaryDirectory.resolve("data").resolve("ui.yml");
        Files.createDirectories(file.getParent());
        Files.writeString(
                file,
                "auction-sort." + player + ": NO_LONGER_A_SORT\n",
                StandardCharsets.UTF_8);

        PlayerUiPreferenceStore store = store("ui.yml");
        store.load();
        assertTrue(store.get("auction-sort", player, Sort.class).isEmpty());
    }

    @Test
    void aMalformedFileDoesNotPreventTheStoreFromWorking() throws Exception {
        Path file = temporaryDirectory.resolve("data").resolve("ui.yml");
        Files.createDirectories(file.getParent());
        // A tab is invalid YAML, the same failure that broke settings.yml.
        Files.writeString(file, "auction-sort: \"x\"\t\n", StandardCharsets.UTF_8);

        PlayerUiPreferenceStore store = store("ui.yml");
        store.load();

        UUID player = UUID.randomUUID();
        store.set("auction-sort", player, Sort.LOWEST_PRICE);
        store.flush();

        PlayerUiPreferenceStore reopened = store("ui.yml");
        reopened.load();
        assertEquals(Sort.LOWEST_PRICE,
                reopened.get("auction-sort", player, Sort.class).orElseThrow());
    }

    @Test
    void flushingWithoutChangesWritesNothing() {
        PlayerUiPreferenceStore store = store("ui.yml");
        store.load();
        store.flush();
        assertFalse(Files.exists(temporaryDirectory.resolve("data").resolve("ui.yml")));
    }
}
