package com.shotzok.afk;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.shotzok.core.ShotzokCorePlugin;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.event.player.PlayerQuitEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PersonalAfkRewardsTest {
    @TempDir Path directory;

    @Test void everyAccountInAnAreaReceivesItsOwnKeysWithoutAddressChecks() throws Exception {
        Harness h = new Harness();
        h.tick(); h.tick();
        verify(h.plugin).depositKeys(h.first.getUniqueId(), "keys", 1D);
        verify(h.plugin).depositKeys(h.second.getUniqueId(), "keys", 1D);
        verify(h.first, never()).getAddress();
        verify(h.second, never()).getAddress();
        h.tick(); h.tick();
        // Slow deposits block only their own next payout.
        verify(h.plugin, times(2)).depositKeys(any(UUID.class), eq("keys"), anyDouble());
    }

    @Test void rankedAccountInsideAreaGetsOneRewardAndOutsideUsesItsPersonalPerk() throws Exception {
        Harness h = new Harness();
        when(h.first.hasPermission("shotzokcore.keyshop.minute-key")).thenReturn(true);
        when(h.second.getLocation()).thenReturn(h.outside);
        h.tick(); h.tick();
        verify(h.plugin).depositKeys(h.first.getUniqueId(), "keys", 1D);
        verify(h.plugin, never()).depositKeys(eq(h.second.getUniqueId()), anyString(), anyDouble());
        when(h.second.hasPermission("shotzokcore.keyshop.minute-key")).thenReturn(true);
        h.tick(); h.tick();
        verify(h.plugin).depositKeys(h.second.getUniqueId(), "keys", 3D);
    }

    @Test void aLaterAccountStartsItsOwnIntervalAndDoesNotWaitForAnotherCycle() throws Exception {
        Harness h = new Harness();
        when(h.second.getLocation()).thenReturn(h.outside);
        h.tick();
        when(h.second.getLocation()).thenReturn(h.inside);
        h.tick();
        verify(h.plugin).depositKeys(h.first.getUniqueId(), "keys", 1D);
        verify(h.plugin, never()).depositKeys(eq(h.second.getUniqueId()), anyString(), anyDouble());
        h.tick();
        verify(h.plugin).depositKeys(h.second.getUniqueId(), "keys", 1D);
    }

    @Test void completedPayoutReleasesOnlyItsOwnAccountAndNotifiesTheRecipient() throws Exception {
        Harness h = new Harness();
        h.tick(); h.tick();
        h.pending.complete(com.shotzok.keyshop.KeyDepositResult.APPLIED);
        h.tick(); h.tick();
        verify(h.plugin, times(2)).depositKeys(h.first.getUniqueId(), "keys", 1D);
        verify(h.plugin, times(1)).depositKeys(h.second.getUniqueId(), "keys", 1D);
        var messages = org.mockito.ArgumentCaptor.forClass(net.kyori.adventure.text.Component.class);
        verify(h.first, atLeastOnce()).sendActionBar(messages.capture());
        assertTrue(messages.getAllValues().stream().anyMatch(message ->
                net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                        .serialize(message).equals("+1 Key")));
    }

    @Test void leavingTheAreaAndDisconnectingResetOnlyThatAccountsProgress() throws Exception {
        Harness h = new Harness();
        h.tick();
        when(h.second.getLocation()).thenReturn(h.outside);
        h.module.onQuit(new PlayerQuitEvent(h.first, net.kyori.adventure.text.Component.empty()));
        h.tick();
        verify(h.plugin, never()).depositKeys(any(UUID.class), anyString(), anyDouble());
        when(h.second.getLocation()).thenReturn(h.inside);
        h.tick();
        verify(h.plugin).depositKeys(h.first.getUniqueId(), "keys", 1D);
        verify(h.plugin, never()).depositKeys(eq(h.second.getUniqueId()), anyString(), anyDouble());
        h.tick();
        verify(h.plugin).depositKeys(h.second.getUniqueId(), "keys", 1D);
    }

    @Test void managedEngineSuppressesStandaloneTimerAndReloadKeepsPendingPayoutBlocked() throws Exception {
        Harness h = new Harness();
        h.invoke("restartRewardEngine");
        verify(h.plugin).manageTimedKeyRewardsExternally(true);
        h.tick(); h.tick();
        h.invoke("restartRewardEngine");
        h.tick(); h.tick();
        verify(h.plugin, times(2)).depositKeys(any(UUID.class), anyString(), anyDouble());
        h.module.onDisable();
        h.pending.complete(com.shotzok.keyshop.KeyDepositResult.REJECTED);
        h.tick();
        verify(h.plugin, times(2)).depositKeys(any(UUID.class), anyString(), anyDouble());
    }

    private final class Harness {
        final ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        final Server server = mock(Server.class);
        final BukkitScheduler scheduler = mock(BukkitScheduler.class);
        final Player first = player();
        final Player second = player();
        final World world = mock(World.class);
        final Location inside = new Location(world, 1, 65, 1);
        final Location outside = new Location(world, 20, 65, 20);
        final CompletableFuture<com.shotzok.keyshop.KeyDepositResult> pending = new CompletableFuture<>();
        final ShotzokAfkPlugin module;

        Harness() throws Exception {
            when(plugin.getDataFolder()).thenReturn(directory.toFile());
            when(plugin.getServer()).thenReturn(server);
            when(plugin.isEnabled()).thenReturn(true);
            // Payouts use the one Keys currency id, never a hardcoded "keys".
            when(plugin.keyCurrency()).thenReturn("keys");
            when(plugin.getLogger()).thenReturn(java.util.logging.Logger.getAnonymousLogger());
            when(server.getScheduler()).thenReturn(scheduler);
            when(server.getPlayer(first.getUniqueId())).thenReturn(first);
            when(server.getPlayer(second.getUniqueId())).thenReturn(second);
            doReturn(List.of(first, second)).when(server).getOnlinePlayers();
            when(world.getName()).thenReturn("world");
            when(first.getLocation()).thenReturn(inside);
            when(second.getLocation()).thenReturn(inside);
            when(plugin.depositKeys(eq(first.getUniqueId()), eq("keys"), anyDouble())).thenReturn(pending);
            when(plugin.depositKeys(eq(second.getUniqueId()), eq("keys"), anyDouble())).thenReturn(new CompletableFuture<>());
            doAnswer(call -> { call.getArgument(1, Runnable.class).run(); return null; })
                    .when(scheduler).runTask(eq(plugin), any(Runnable.class));
            module = new ShotzokAfkPlugin(plugin);
            YamlConfiguration config = new YamlConfiguration();
            config.set("rewards.interval-seconds", 2);
            config.set("rewards.passive-ranked-amount", 3);
            set("config", config);
            set("ready", true);
            set("areas", List.of(new AfkArea("zone", "world", 0, 60, 0, 10, 70, 10)));
        }

        Player player() {
            Player p = mock(Player.class);
            when(p.getUniqueId()).thenReturn(UUID.randomUUID());
            return p;
        }
        void set(String name, Object value) throws Exception {
            var field = ShotzokAfkPlugin.class.getDeclaredField(name);
            field.setAccessible(true); field.set(module, value);
        }
        void tick() throws Exception { invoke("runRewardTick"); }
        void invoke(String name) throws Exception {
            var method = ShotzokAfkPlugin.class.getDeclaredMethod(name);
            method.setAccessible(true); method.invoke(module);
        }
    }
}
