package com.shotzok.killrewards;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.shotzok.core.ShotzokCorePlugin;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import org.bukkit.Server;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The anti-farming record must be on disk before its reward is paid, and that
 * barrier must not run on the main thread. These cover the replacement barrier:
 * writes coalesce, and no caller is told its own record is durable early.
 */
final class KillRewardDurabilityBarrierTest {
    @TempDir
    Path temporary;

    private ShotzokKillRewardsPlugin module() {
        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        Server server = mock(Server.class);
        when(plugin.getDataFolder()).thenReturn(temporary.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getLogger("kill-rewards-test"));
        when(plugin.getServer()).thenReturn(server);
        when(server.getPluginManager()).thenReturn(mock(PluginManager.class));
        when(plugin.getResource("kill-rewards.yml")).thenAnswer(invocation ->
                ShotzokKillRewardsPlugin.class
                        .getResourceAsStream("/kill-rewards.yml"));
        ShotzokKillRewardsPlugin module = new ShotzokKillRewardsPlugin(plugin);
        module.onEnable();
        return module;
    }

    private Path history() {
        return temporary.resolve("data").resolve("kill-rewards.yml");
    }

    @Test
    void aRecordIsOnDiskBeforeItsBarrierReportsSuccess() throws Exception {
        ShotzokKillRewardsPlugin module = module();
        UUID killer = UUID.randomUUID();
        UUID victim = UUID.randomUUID();
        long at = System.currentTimeMillis();

        module.recordKill(killer, victim, at);
        assertTrue(module.persistHistory().get(10, TimeUnit.SECONDS),
                "the barrier reported failure");

        YamlConfiguration written = YamlConfiguration.loadConfiguration(
                history().toFile());
        assertEquals(
                List.of(at),
                written.getLongList("history." + killer + "." + victim),
                "the barrier completed before the record reached disk");
        module.onDisable();
    }

    @Test
    void aBurstOfKillsCoalescesAndEveryRecordStillLands() throws Exception {
        ShotzokKillRewardsPlugin module = module();
        UUID killer = UUID.randomUUID();
        long at = System.currentTimeMillis();
        List<UUID> victims = new ArrayList<>();
        List<CompletableFuture<Boolean>> barriers = new ArrayList<>();

        // Kills land far faster than the disk. Each still has to be durable
        // before its own reward, but they must not queue one rewrite apiece.
        for (int index = 0; index < 25; index++) {
            UUID victim = UUID.randomUUID();
            victims.add(victim);
            module.recordKill(killer, victim, at + index);
            barriers.add(module.persistHistory());
        }

        for (CompletableFuture<Boolean> barrier : barriers) {
            assertTrue(barrier.get(10, TimeUnit.SECONDS),
                    "a coalesced barrier reported failure");
        }
        YamlConfiguration written = YamlConfiguration.loadConfiguration(
                history().toFile());
        for (int index = 0; index < victims.size(); index++) {
            assertEquals(
                    List.of(at + index),
                    written.getLongList(
                            "history." + killer + "." + victims.get(index)),
                    "record " + index + " was lost by coalescing");
        }
        module.onDisable();
    }

    @Test
    void recordsMadeAfterTheLastWriteAreStillFlushedOnShutdown() throws Exception {
        ShotzokKillRewardsPlugin module = module();
        UUID killer = UUID.randomUUID();
        UUID early = UUID.randomUUID();
        UUID late = UUID.randomUUID();
        long at = System.currentTimeMillis();

        module.recordKill(killer, early, at);
        assertTrue(module.persistHistory().get(10, TimeUnit.SECONDS));
        // Recorded after the barrier above, so only shutdown can save it.
        module.recordKill(killer, late, at + 1);
        module.onDisable();

        String written = Files.readString(history());
        assertTrue(written.contains(early.toString()), "the flushed record was lost");
        assertTrue(written.contains(late.toString()),
                "a record made after the last barrier never reached disk");
    }
}
