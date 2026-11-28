package com.shotzok.tpa;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** A vanished player is unreachable by TPA, and only real damage cancels a warmup. */
class TpaVanishAndDamageTest {
    @BeforeAll static void bootstrap() { PaperRegistryTestBootstrap.install(); }

    @Test
    void requestToAVanishedPlayerIsPlayerNotFound(@TempDir Path dir) throws Exception {
        ShotzokCorePlugin plugin = plugin(dir);
        ShotzokTpaPlugin module = module(plugin);
        Player requester = player("Requester");
        Player hidden = player("Hidden");
        when(requester.canSee(hidden)).thenReturn(false);
        when(requester.hasPermission(anyString())).thenReturn(true);
        when(plugin.getServer().getPlayerExact("Hidden")).thenReturn(hidden);

        for (TpaType type : TpaType.values()) {
            module.beginRequest(requester, type, "Hidden");
        }

        TpaRequestInbox inbox = (TpaRequestInbox) get(module, "requestInbox");
        assertTrue(inbox.requests(hidden.getUniqueId()).isEmpty());
        // Refused before any reception, ignore or balance check could leak state.
        verify(plugin, never()).isIgnoring(any(), any());
        verify(plugin, never()).keyBalance(any(), anyString());
        verify(hidden, never()).sendMessage(any(net.kyori.adventure.text.Component.class));
    }

    @Test
    void acceptingAfterTheTargetVanishedDropsTheRequest(@TempDir Path dir) throws Exception {
        ShotzokCorePlugin plugin = plugin(dir);
        ShotzokTpaPlugin module = module(plugin);
        Player requester = player("Requester");
        Player target = player("Target");
        when(requester.canSee(target)).thenReturn(false);
        when(plugin.getServer().getPlayer(requester.getUniqueId())).thenReturn(requester);
        when(plugin.getServer().getPlayer(target.getUniqueId())).thenReturn(target);
        TpaRequest request = new TpaRequest(UUID.randomUUID(), requester.getUniqueId(),
                target.getUniqueId(), TpaType.TPA, System.currentTimeMillis() + 60_000);
        TpaRequestInbox inbox = (TpaRequestInbox) get(module, "requestInbox");
        inbox.add(request);

        Method complete = ShotzokTpaPlugin.class.getDeclaredMethod("complete", TpaRequest.class, Player.class);
        complete.setAccessible(true);
        complete.invoke(module, request, target);

        assertTrue(inbox.requests(target.getUniqueId()).isEmpty());
        assertTrue(((Map<?, ?>) get(module, "warmupsByMovingPlayer")).isEmpty());
        verify(requester, never()).teleport(any(Location.class));
        verify(target, never()).teleport(any(Location.class));
    }

    @Test
    void composerListsOnlyPlayersTheViewerCanSee(@TempDir Path dir) throws Exception {
        ShotzokCorePlugin plugin = plugin(dir);
        ShotzokTpaPlugin module = module(plugin);
        Player viewer = player("Viewer");
        Player visible = player("Visible");
        Player hidden = player("Hidden");
        when(viewer.canSee(hidden)).thenReturn(false);
        TpaComposerMenu menu = new TpaComposerMenu(module);
        Method targets = TpaComposerMenu.class.getDeclaredMethod("onlineTargets", Player.class);
        targets.setAccessible(true);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getOnlinePlayers).thenAnswer(call -> List.of(viewer, visible, hidden));
            assertEquals(List.of(visible), targets.invoke(menu, viewer));
        }
        when(plugin.getServer().getOnlinePlayers()).thenAnswer(call -> List.of(viewer, visible, hidden));
        assertEquals(List.of("Visible"), module.onTabComplete(viewer, "tpa", new String[] {""}));
    }

    @ParameterizedTest
    @CsvSource({"false,2.0,true", "false,0.0,false", "true,2.0,false"})
    void onlyRealDamageCancelsTheWarmup(boolean cancelled, double finalDamage, boolean cancels,
            @TempDir Path dir) throws Exception {
        ShotzokCorePlugin plugin = plugin(dir);
        ShotzokTpaPlugin module = module(plugin);
        Player requester = player("Requester");
        Player receiver = player("Receiver");
        when(requester.getLocation()).thenReturn(new Location(mock(World.class), 0, 70, 0));
        BukkitScheduler scheduler = mock(BukkitScheduler.class);
        BukkitTask task = mock(BukkitTask.class);
        when(scheduler.runTaskTimer(eq(plugin), any(Runnable.class), eq(0L), eq(20L))).thenReturn(task);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
            bukkit.when(() -> Bukkit.getPlayer(requester.getUniqueId())).thenReturn(requester);
            bukkit.when(() -> Bukkit.getPlayer(receiver.getUniqueId())).thenReturn(receiver);
            Method start = ShotzokTpaPlugin.class.getDeclaredMethod("startWarmup", Player.class, Player.class,
                    Player.class, Player.class, int.class, Location.class, TpaDestinationSafety.Result.class);
            start.setAccessible(true);
            start.invoke(module, requester, receiver, requester, receiver, 5,
                    requester.getLocation(), TpaDestinationSafety.Result.safeResult());
            EntityDamageEvent damage = mock(EntityDamageEvent.class);
            when(damage.getEntity()).thenReturn(requester);
            when(damage.isCancelled()).thenReturn(cancelled);
            when(damage.getFinalDamage()).thenReturn(finalDamage);
            module.onDamage(damage);
        }
        Map<?, ?> warmups = (Map<?, ?>) get(module, "warmupsByMovingPlayer");
        assertEquals(!cancels, warmups.containsKey(requester.getUniqueId()));
        verify(task, times(cancels ? 1 : 0)).cancel();
    }

    private static ShotzokTpaPlugin module(ShotzokCorePlugin plugin) throws Exception {
        ShotzokTpaPlugin module = new ShotzokTpaPlugin(plugin);
        set(module, "config", new YamlConfiguration());
        return module;
    }

    private static ShotzokCorePlugin plugin(Path dir) {
        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        when(plugin.getDataFolder()).thenReturn(dir.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(plugin.getServer()).thenReturn(mock(Server.class));
        return plugin;
    }

    private static Player player(String name) {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.getName()).thenReturn(name);
        when(player.isOnline()).thenReturn(true);
        when(player.canSee(any(Player.class))).thenReturn(true);
        return player;
    }

    private static Object get(Object object, String name) throws Exception {
        Field field = object.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(object);
    }

    private static void set(Object object, String name, Object value) throws Exception {
        Field field = object.getClass().getDeclaredField(name); field.setAccessible(true); field.set(object, value);
    }
}
