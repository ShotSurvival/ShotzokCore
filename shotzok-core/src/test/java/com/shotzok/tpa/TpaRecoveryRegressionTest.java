package com.shotzok.tpa;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Exercises real warmup completion and reconnect handling. */
class TpaRecoveryRegressionTest {
    @BeforeAll static void bootstrap() { PaperRegistryTestBootstrap.install(); }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"true,true,false", "true,false,true", "false,true,false", "false,false,true"})
    void rechecksTheDestinationBeforeCharging(boolean initiallySafe, boolean changedBlock, boolean allowed, @TempDir Path dir) throws Exception {
        ShotzokCorePlugin plugin = plugin(dir);
        Server server = plugin.getServer();
        ShotzokTpaPlugin module = new ShotzokTpaPlugin(plugin);
        YamlConfiguration config = new YamlConfiguration();
        config.set("teleport.warmup-seconds", 5);
        config.set("teleport.cancel-on-movement", true);
        config.set("safety.enabled", true);
        set(module, "config", config);
        Player requester = player("Requester");
        Player receiver = player("Receiver");
        World world = mock(World.class);
        Location safe = new Location(world, 0, 65, 0);
        Location lava = changedBlock ? new Location(world, 20, 60, 20) : safe;
        when(requester.getLocation()).thenReturn(safe);
        when(receiver.getLocation()).thenReturn(safe);
        when(receiver.teleport(any(Location.class))).thenReturn(true);
        when(plugin.keyBalance(requester, "keys")).thenReturn(100D);
        when(plugin.withdrawKeys(requester, "keys", 50D)).thenReturn(true);
        when(server.getPlayer(requester.getUniqueId())).thenReturn(requester);
        when(server.getPlayer(receiver.getUniqueId())).thenReturn(receiver);
        TpaRequest request = new TpaRequest(UUID.randomUUID(), requester.getUniqueId(),
                receiver.getUniqueId(), TpaType.TPA_HERE, System.currentTimeMillis() + 60_000);
        ((TpaRequestInbox) get(module, "requestInbox")).add(request);
        AtomicReference<Runnable> tick = new AtomicReference<>();
        BukkitScheduler scheduler = mock(BukkitScheduler.class);
        when(scheduler.runTaskTimer(eq(plugin), any(Runnable.class), eq(0L), eq(20L)))
                .thenAnswer(call -> { tick.set(call.getArgument(1)); return mock(BukkitTask.class); });
        try (var bukkit = mockStatic(Bukkit.class);
             var safety = mockStatic(TpaDestinationSafety.class)) {
            bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
            bukkit.when(() -> Bukkit.getPlayer(requester.getUniqueId())).thenReturn(requester);
            bukkit.when(() -> Bukkit.getPlayer(receiver.getUniqueId())).thenReturn(receiver);
            safety.when(() -> TpaDestinationSafety.assess(any(Location.class), anyInt()))
                    .thenReturn(initiallySafe ? TpaDestinationSafety.Result.safeResult() : TpaDestinationSafety.Result.unsafeResult("lava"),
                    !changedBlock && initiallySafe ? TpaDestinationSafety.Result.safeResult() : TpaDestinationSafety.Result.unsafeResult("lava"));
            var complete = ShotzokTpaPlugin.class.getDeclaredMethod("complete", TpaRequest.class, Player.class);
            complete.setAccessible(true);
            // The request has already passed the safe confirmation/auto-accept gate.
            complete.invoke(module, request, receiver);
            when(requester.getLocation()).thenReturn(lava);
            PlayerMoveEvent moved = mock(PlayerMoveEvent.class);
            when(moved.getPlayer()).thenReturn(requester);
            when(moved.hasChangedBlock()).thenReturn(true);
            when(moved.getFrom()).thenReturn(safe);
            when(moved.getTo()).thenReturn(lava);
            module.onMove(moved);
            for (int second = 0; second <= 5; second++) tick.get().run();
            verify(receiver, times(allowed ? 1 : 0)).teleport(any(Location.class));
            verify(plugin, times(allowed ? 1 : 0)).withdrawKeys(requester, "keys", 50D);
            safety.verify(() -> TpaDestinationSafety.assess(any(Location.class), anyInt()), times(2));
        }
    }

    @Test void quittingPreservesAnUnexpiredRequestCooldown(@TempDir Path dir) throws Exception {
        ShotzokTpaPlugin module = new ShotzokTpaPlugin(plugin(dir));
        Player player = player("CooldownPlayer");
        @SuppressWarnings("unchecked") Map<UUID, Long> cooldowns = (Map<UUID, Long>) get(module, "cooldowns");
        cooldowns.put(player.getUniqueId(), System.currentTimeMillis() + 30_000);
        PlayerQuitEvent quit = mock(PlayerQuitEvent.class);
        when(quit.getPlayer()).thenReturn(player);
        module.onQuit(quit);
        assertTrue(cooldowns.containsKey(player.getUniqueId()));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"TPA,true", "TPA_HERE,true", "TPA,false"})
    void movingPlayerGetsOneBlockAllowanceFromWarmupStart(
            TpaType type, boolean cancelOnMovement, @TempDir Path dir
    ) throws Exception {
        ShotzokCorePlugin plugin = plugin(dir);
        ShotzokTpaPlugin module = new ShotzokTpaPlugin(plugin);
        YamlConfiguration config = new YamlConfiguration();
        config.set("teleport.cancel-on-movement", cancelOnMovement);
        set(module, "config", config);
        Player requester = player("Requester");
        Player receiver = player("Receiver");
        Player moving = type == TpaType.TPA ? requester : receiver;
        Player destination = type == TpaType.TPA ? receiver : requester;
        // Location holds its world weakly; keep the mock strongly reachable or a GC mid-test
        // turns every getWorld() into "World unloaded".
        World world = mock(World.class);
        Location start = new Location(world, 0.75, 70, 0);
        when(moving.getLocation()).thenReturn(start);
        BukkitScheduler scheduler = mock(BukkitScheduler.class);
        BukkitTask task = mock(BukkitTask.class);
        when(scheduler.runTaskTimer(eq(plugin), any(Runnable.class), eq(0L), eq(20L))).thenReturn(task);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
            bukkit.when(() -> Bukkit.getPlayer(requester.getUniqueId())).thenReturn(requester);
            bukkit.when(() -> Bukkit.getPlayer(receiver.getUniqueId())).thenReturn(receiver);
            var begin = ShotzokTpaPlugin.class.getDeclaredMethod("startWarmup", Player.class, Player.class,
                    Player.class, Player.class, int.class, Location.class, TpaDestinationSafety.Result.class);
            begin.setAccessible(true);
            begin.invoke(module, requester, receiver, moving, destination, 5, start,
                    TpaDestinationSafety.Result.safeResult());
            @SuppressWarnings("unchecked") Map<UUID, Object> warmups = (Map<UUID, Object>) get(module, "warmupsByMovingPlayer");
            Object warmup = warmups.get(moving.getUniqueId());
            Location previous = start;
            for (double distance : new double[] {0.1, 0.5, 0.99}) {
                Location current = start.clone().add(distance, 0, 0);
                module.onMove(new PlayerMoveEvent(moving, previous, current));
                assertSame(warmup, warmups.get(moving.getUniqueId()));
                previous = current;
            }
            verify(task, never()).cancel();
            module.onMove(new PlayerMoveEvent(moving, previous, start.clone().add(1, 0, 0)));
            assertEquals(!cancelOnMovement, warmups.containsKey(moving.getUniqueId()));
            verify(task, times(cancelOnMovement ? 1 : 0)).cancel();
        } finally {
            java.lang.ref.Reference.reachabilityFence(world);
        }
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
