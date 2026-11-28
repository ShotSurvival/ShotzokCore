package com.shotzok.killrewards;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.shotzok.core.ShotzokCorePlugin;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class KillRewardHistoryIntegrityTest {
    @TempDir
    Path temporary;

    @Test
    void anUnparseableHistoryIsBackedUpAndNeverOverwritten() throws Exception {
        Path data = Files.createDirectories(temporary.resolve("data"));
        Path history = data.resolve("kill-rewards.yml");
        byte[] ownerBytes = "history:\n  broken: [\n    - {\n"
                .getBytes(StandardCharsets.UTF_8);
        Files.write(history, ownerBytes);
        ShotzokKillRewardsPlugin module = module();

        module.loadHistory();

        assertTrue(module.historyUnreadable());
        module.recordKill(UUID.randomUUID(), UUID.randomUUID(), 1_000L);
        assertFalse(module.persistHistory().get());
        module.onDisable();
        assertArrayEquals(ownerBytes, Files.readAllBytes(history));
        try (var backups = Files.list(data.resolve("backups"))) {
            List<Path> copies = backups.toList();
            assertEquals(1, copies.size());
            assertArrayEquals(ownerBytes, Files.readAllBytes(copies.getFirst()));
        }
    }

    @Test
    void anAbsentHistoryIsAFreshStartNotAFailure() {
        ShotzokKillRewardsPlugin module = module();

        module.loadHistory();

        assertFalse(module.historyUnreadable());
    }

    @Test
    void rewardsListenAfterTheDeathIsFinalAndSkipCancelledDeaths() throws Exception {
        Method handler = ShotzokKillRewardsPlugin.class.getMethod(
                "onPlayerDeath", PlayerDeathEvent.class);
        EventHandler annotation = handler.getAnnotation(EventHandler.class);
        assertEquals(EventPriority.MONITOR, annotation.priority());
        assertTrue(annotation.ignoreCancelled());
    }

    private ShotzokKillRewardsPlugin module() {
        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        when(plugin.getDataFolder()).thenReturn(temporary.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getLogger("KillRewardHistoryIntegrityTest"));
        return new ShotzokKillRewardsPlugin(plugin);
    }
}
