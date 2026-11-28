package com.shotzok.challenges;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ChallengeDataStoreTest {
    @TempDir
    Path temporaryFolder;

    @Test
    void rapidProgressSavesCoalesceAndPersistTheLatestSnapshot() throws Exception {
        JavaPlugin plugin = mock(JavaPlugin.class);
        when(plugin.getLogger()).thenReturn(Logger.getLogger("ChallengeDataStoreTest"));
        ChallengeDataFileWriter writer = mock(ChallengeDataFileWriter.class);
        CountDownLatch firstWriteStarted = new CountDownLatch(1);
        CountDownLatch releaseFirstWrite = new CountDownLatch(1);
        AtomicInteger writes = new AtomicInteger();
        AtomicReference<String> lastContents = new AtomicReference<>("");
        when(writer.write(any(UUID.class), anyString())).thenAnswer(invocation -> {
            if (writes.incrementAndGet() == 1) {
                firstWriteStarted.countDown();
                assertTrue(releaseFirstWrite.await(5, TimeUnit.SECONDS));
            }
            lastContents.set(invocation.getArgument(1));
            return true;
        });
        ChallengeDataStore store = new ChallengeDataStore(
                plugin,
                temporaryFolder.toFile(),
                writer);
        ChallengePlayerData data = new ChallengePlayerData(
                UUID.randomUUID(),
                "C8SyntheticPlayer",
                "2026-07-27",
                "",
                Map.of(),
                Map.of());

        store.save(data);
        assertTrue(firstWriteStarted.await(5, TimeUnit.SECONDS));
        for (int progress = 1; progress <= 100; progress++) {
            data.setProgress("mining_stone", progress);
            store.save(data);
        }
        releaseFirstWrite.countDown();

        assertTrue(store.saveAndWait(data));
        store.shutdown();

        assertTrue(writes.get() <= 3, "Expected the 100 queued updates to be coalesced");
        assertTrue(lastContents.get().contains("mining_stone: 100"));
    }
}
