package com.shotzok.core;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PurchaseNotificationQueueTest {
    @Test
    void bedrockPrefixedNameNeverSharesAJavaPlayersQueue(@TempDir Path dir) {
        assertNotEquals(PurchaseNotificationQueue.nameKey(".noah"), PurchaseNotificationQueue.nameKey("noah"));
        assertFalse(PurchaseNotificationQueue.nameKey(".noah").contains("."));
        assertEquals("noah_1", PurchaseNotificationQueue.nameKey("Noah_1"));

        PurchaseNotificationQueue queue = queue(dir);
        queue.queue(null, ".noah", "bedrock rank", 10);
        queue.queue(null, "noah", "java keys", 10);

        assertEquals(List.of("java keys"), queue.take(UUID.randomUUID(), "Noah"));
        assertEquals(List.of("bedrock rank"), queue.take(UUID.randomUUID(), ".noah"));
    }

    @Test
    void uuidAndNameEntriesAreDeliveredOnceAndSurviveARestart(@TempDir Path dir) {
        UUID id = UUID.randomUUID();
        PurchaseNotificationQueue first = queue(dir);
        first.queue(id, "Steve", "one", 2);
        first.queue(id, "Steve", "two", 2);
        first.queue(id, "Steve", "three", 2);
        first.queue(null, "Steve", "by name", 2);

        PurchaseNotificationQueue restarted = queue(dir);
        assertEquals(List.of("two", "three", "by name"), restarted.take(id, "Steve"));
        assertEquals(List.of(), restarted.take(id, "Steve"));
        assertEquals(List.of(), queue(dir).take(id, "Steve"));
    }

    @Test
    void legacyLowerCaseNameEntriesAreMigrated(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("purchase-notifications.yml"), """
                pending:
                  alex:
                    name: Alex
                    messages:
                    - '&aRank received!'
                """, StandardCharsets.UTF_8);

        assertEquals(List.of("&aRank received!"), queue(dir).take(UUID.randomUUID(), "Alex"));
        assertFalse(Files.readString(dir.resolve("purchase-notifications.yml")).contains("pending"));
    }

    @Test
    void unreadableFileIsMovedAsideInsteadOfOverwritten(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("purchase-notifications.yml");
        Files.writeString(file, "pending: [", StandardCharsets.UTF_8);
        PurchaseNotificationQueue queue = queue(dir);
        queue.queue(null, "Alex", "new", 10);
        try (var files = Files.list(dir)) {
            assertTrue(files.anyMatch(path -> path.getFileName().toString()
                    .startsWith("purchase-notifications.yml.corrupt-")));
        }
        assertEquals(List.of("new"), queue(dir).take(UUID.randomUUID(), "Alex"));
    }

    private static PurchaseNotificationQueue queue(Path dir) {
        return new PurchaseNotificationQueue(dir.resolve("purchase-notifications.yml"), Logger.getAnonymousLogger());
    }
}
