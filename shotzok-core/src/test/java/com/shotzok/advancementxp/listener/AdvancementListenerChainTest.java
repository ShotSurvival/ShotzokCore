package com.shotzok.advancementxp.listener;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.shotzok.advancementxp.config.PluginConfig;
import com.shotzok.advancementxp.data.PendingAdvancementKeyReward;
import com.shotzok.advancementxp.data.PlayerData;
import com.shotzok.advancementxp.data.PlayerDataService;
import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.keyshop.KeyDepositResult;
import java.util.ArrayDeque;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;
import org.bukkit.NamespacedKey;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.advancement.Advancement;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerAdvancementDoneEvent;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.Test;

class AdvancementListenerChainTest {
    private static final String NETHER_ENTRY = "minecraft:story/enter_the_nether";
    private static final String NETHER_ROOT = "minecraft:nether/root";

    @Test
    void aSecondAdvancementDuringAnInFlightRewardIsQueuedNotHeld() {
        Fixture f = new Fixture();

        // Entering the Nether grants both advancements in the same tick,
        // before the first reward's scheduled continuation has run.
        f.listener.onAdvancement(f.event(NETHER_ENTRY));
        assertTrue(f.data.pendingAdvancementKeyReward().isPresent());
        f.listener.onAdvancement(f.event(NETHER_ROOT));
        f.drain();

        verify(f.plugin, times(2)).depositKeys(f.playerId, "shotkeys", 3.0D);
        assertEquals(Set.of(NETHER_ENTRY, NETHER_ROOT), f.data.rewardedAdvancements());
        assertTrue(f.data.pendingAdvancementKeyReward().isEmpty());
    }

    @Test
    void aPendingRewardLoadedFromDiskIsStillAManualHold() {
        Fixture f = new Fixture();
        f.data.setPendingAdvancementKeyReward(
                new PendingAdvancementKeyReward(NETHER_ENTRY, 3));

        f.listener.onAdvancement(f.event(NETHER_ROOT));
        f.drain();

        verify(f.plugin, never()).depositKeys(any(UUID.class), anyString(), anyDouble());
        assertTrue(f.data.rewardedAdvancements().isEmpty());
    }

    @Test
    void anAdvancementEarnedInAnEventWorldPaysNoKeys() {
        Fixture f = new Fixture();
        World arena = mock(World.class);
        when(arena.getName()).thenReturn("shotzok_event_crystal_abc_12345678");
        when(f.player.getWorld()).thenReturn(arena);
        when(f.plugin.isEventWorld("shotzok_event_crystal_abc_12345678")).thenReturn(true);

        f.listener.onAdvancement(f.event(NETHER_ENTRY));
        f.drain();

        verify(f.plugin, never()).depositKeys(any(UUID.class), anyString(), anyDouble());
        assertTrue(f.data.pendingAdvancementKeyReward().isEmpty());
        assertTrue(f.data.rewardedAdvancements().isEmpty());
    }

    @Test
    void anAdvancementEarnedWhileHoldingAnEventKitPaysNoKeys() {
        Fixture f = new Fixture();
        when(f.plugin.hasEventInventory(f.playerId)).thenReturn(true);

        f.listener.onAdvancement(f.event(NETHER_ENTRY));
        f.drain();

        verify(f.plugin, never()).depositKeys(any(UUID.class), anyString(), anyDouble());
    }

    @Test
    void anUnknownDepositOutcomeKeepsTheDurableHoldAndStopsTheChain() {
        Fixture f = new Fixture();
        when(f.plugin.depositKeys(any(UUID.class), eq("shotkeys"), anyDouble()))
                .thenReturn(CompletableFuture.completedFuture(KeyDepositResult.UNKNOWN));

        f.listener.onAdvancement(f.event(NETHER_ENTRY));
        f.listener.onAdvancement(f.event(NETHER_ROOT));
        f.drain();

        // Only the first deposit ran; its receipt stays pending (never rolled
        // back), so neither a replay nor the queued advancement can pay again.
        verify(f.plugin, times(1)).depositKeys(any(UUID.class), anyString(), anyDouble());
        assertEquals(new PendingAdvancementKeyReward(NETHER_ENTRY, 3),
                f.data.pendingAdvancementKeyReward().orElseThrow());
        assertTrue(f.data.rewardedAdvancements().isEmpty());

        f.listener.onAdvancement(f.event("minecraft:story/mine_stone"));
        f.drain();
        verify(f.plugin, times(1)).depositKeys(any(UUID.class), anyString(), anyDouble());
    }

    @Test
    void aRejectedDepositRollsBackAndContinuesTheChain() {
        Fixture f = new Fixture();
        when(f.plugin.depositKeys(any(UUID.class), eq("shotkeys"), anyDouble()))
                .thenReturn(CompletableFuture.completedFuture(KeyDepositResult.REJECTED));

        f.listener.onAdvancement(f.event(NETHER_ENTRY));
        f.listener.onAdvancement(f.event(NETHER_ROOT));
        f.drain();

        verify(f.plugin, times(2)).depositKeys(any(UUID.class), anyString(), anyDouble());
        assertTrue(f.data.pendingAdvancementKeyReward().isEmpty());
    }

    private static final class Fixture {
        final ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        final PlayerDataService dataService = mock(PlayerDataService.class);
        final PluginConfig config = mock(PluginConfig.class);
        final Player player = mock(Player.class);
        final UUID playerId = UUID.fromString("cccccccc-cccc-cccc-cccc-cccccccccccc");
        final PlayerData data = new PlayerData(playerId, "Tester", 1, 0L, Set.of(), Set.of());
        final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        final AdvancementListener listener;

        Fixture() {
            when(config.keyRewardsEnabled()).thenReturn(true);
            when(config.keysForAdvancement(anyString())).thenReturn(3);
            when(player.getUniqueId()).thenReturn(playerId);
            when(dataService.get(player)).thenReturn(data);
            when(dataService.saveDurable(data))
                    .thenReturn(CompletableFuture.completedFuture(true));
            when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
            // A renamed currency proves the payout reads keyshop.yml's id.
            when(plugin.keyCurrency()).thenReturn("shotkeys");
            when(plugin.depositKeys(any(UUID.class), eq("shotkeys"), anyDouble()))
                    .thenReturn(CompletableFuture.completedFuture(KeyDepositResult.APPLIED));
            Server server = mock(Server.class);
            BukkitScheduler scheduler = mock(BukkitScheduler.class);
            when(plugin.getServer()).thenReturn(server);
            when(server.getScheduler()).thenReturn(scheduler);
            when(scheduler.runTask(eq(plugin), any(Runnable.class))).thenAnswer(call -> {
                tasks.add(call.getArgument(1));
                return null;
            });
            listener = new AdvancementListener(config, dataService, plugin);
        }

        PlayerAdvancementDoneEvent event(String key) {
            PlayerAdvancementDoneEvent event = mock(PlayerAdvancementDoneEvent.class);
            Advancement advancement = mock(Advancement.class);
            when(advancement.getKey()).thenReturn(NamespacedKey.fromString(key));
            when(event.getPlayer()).thenReturn(player);
            when(event.getAdvancement()).thenReturn(advancement);
            return event;
        }

        void drain() {
            for (int guard = 0; guard < 100 && !tasks.isEmpty(); guard++) {
                tasks.remove().run();
            }
            assertTrue(tasks.isEmpty(), "reward chain did not settle");
        }
    }
}
