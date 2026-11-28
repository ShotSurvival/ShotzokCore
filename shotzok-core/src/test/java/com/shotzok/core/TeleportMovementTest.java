package com.shotzok.core;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import com.shotzok.homes.ShotzokHomesPlugin;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class TeleportMovementTest {
    @BeforeAll
    static void bootstrap() {
        PaperRegistryTestBootstrap.install();
    }

    @ParameterizedTest
    @CsvSource({
            "0,0,0,false", "0.0001,0,0,false", "0.1,0,0,false", "0.999999,0,0,false",
            "1,0,0,true", "-1,0,0,true", "0,1,0,true", "0,-1,0,true", "0,0,1,true",
            "0.6,0,0.6,false", "0.8,0,0.8,true", "0.5,0.5,0.5,false", "2,0,0,true"
    })
    void usesActualDistanceFromStartIncludingVerticalAndDiagonalMovement(
            double x, double y, double z, boolean cancelled
    ) {
        World world = mock(World.class);
        Location start = new Location(world, 0.75, 70, -0.25);
        Location current = start.clone().add(x, y, z);
        current.setYaw(170);
        current.setPitch(-80);
        assertEquals(cancelled, TeleportMovement.hasMovedOneBlock(start, current));
    }

    @Test
    void worldChangesAndInvalidPositionsRemainCancellationConditions() {
        Location start = new Location(mock(World.class), 0, 70, 0);
        assertTrue(TeleportMovement.hasMovedOneBlock(start, new Location(mock(World.class), 0, 70, 0)));
        assertTrue(TeleportMovement.hasMovedOneBlock(start, new Location(null, 0, 70, 0)));
        assertTrue(TeleportMovement.hasMovedOneBlock(start, start.clone().add(Double.NaN, 0, 0)));
        assertTrue(TeleportMovement.hasMovedOneBlock(start, start.clone().add(Double.POSITIVE_INFINITY, 0, 0)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"homes", "spawn"})
    void homeAndSpawnWarmupsAllowSmallStepsAcrossBlockEdgesButCancelAtOneBlock(
            String feature, @TempDir Path directory
    ) throws Exception {
        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        when(plugin.getDataFolder()).thenReturn(directory.toFile());
        Object module = feature.equals("homes") ? new ShotzokHomesPlugin(plugin) : new ShotzokSpawnPlugin(plugin);
        YamlConfiguration config = new YamlConfiguration();
        config.set("teleport.sounds.cancel.enabled", false);
        Field configField = module.getClass().getDeclaredField("config");
        configField.setAccessible(true);
        configField.set(module, config);
        Field pendingField = module.getClass().getDeclaredField("pendingTeleports");
        pendingField.setAccessible(true);
        @SuppressWarnings("unchecked") Map<UUID, Object> pending = (Map<UUID, Object>) pendingField.get(module);
        Player player = mock(Player.class);
        UUID playerId = UUID.randomUUID();
        when(player.getUniqueId()).thenReturn(playerId);
        when(player.getName()).thenReturn("Traveller");
        Location start = new Location(mock(World.class), 0.75, 70, 0);
        BukkitTask warmup = mock(BukkitTask.class);
        BukkitTask countdown = mock(BukkitTask.class);
        var constructor = Class.forName(module.getClass().getName() + "$PendingTeleport")
                .getDeclaredConstructor(BukkitTask.class, BukkitTask.class, Location.class,
                        DestinationTeleport.Preload.class);
        constructor.setAccessible(true);
        Object teleport = constructor.newInstance(warmup, countdown, start.clone(),
                new DestinationTeleport(plugin).preload(null));
        pending.put(playerId, teleport);

        Location previous = start;
        for (double distance : new double[] {0.1, 0.5, 0.99}) {
            Location current = start.clone().add(distance, 0, 0);
            move(module, new PlayerMoveEvent(player, previous, current));
            assertSame(teleport, pending.get(playerId));
            previous = current;
        }
        verify(warmup, never()).cancel();
        move(module, new PlayerMoveEvent(player, previous, start.clone().add(1, 0, 0)));
        assertFalse(pending.containsKey(playerId));
        verify(warmup).cancel();
        verify(countdown).cancel();
    }

    @ParameterizedTest
    @CsvSource({"false,0.5,true", "false,0.0,false", "true,4.0,false", "false,NaN,false"})
    void onlyRealUncancelledDamageCancelsAWarmup(boolean cancelled, double finalDamage, boolean cancels) {
        assertEquals(cancels, TeleportMovement.damageCancelsWarmup(cancelled, finalDamage));
        EntityDamageEvent event = mock(EntityDamageEvent.class);
        when(event.isCancelled()).thenReturn(cancelled);
        when(event.getFinalDamage()).thenReturn(finalDamage);
        assertEquals(cancels, TeleportMovement.damageCancelsWarmup(event));
    }

    @ParameterizedTest
    @CsvSource({"homes,2.0,true", "homes,0.0,false", "spawn,2.0,true", "spawn,0.0,false"})
    void homeAndSpawnWarmupsCancelOnRealDamage(
            String feature, double finalDamage, boolean cancels, @TempDir Path directory
    ) throws Exception {
        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        when(plugin.getDataFolder()).thenReturn(directory.toFile());
        Object module = feature.equals("homes") ? new ShotzokHomesPlugin(plugin) : new ShotzokSpawnPlugin(plugin);
        YamlConfiguration config = new YamlConfiguration();
        config.set("teleport.sounds.cancel.enabled", false);
        Field configField = module.getClass().getDeclaredField("config");
        configField.setAccessible(true);
        configField.set(module, config);
        Field pendingField = module.getClass().getDeclaredField("pendingTeleports");
        pendingField.setAccessible(true);
        @SuppressWarnings("unchecked") Map<UUID, Object> pending = (Map<UUID, Object>) pendingField.get(module);
        Player player = mock(Player.class);
        UUID playerId = UUID.randomUUID();
        when(player.getUniqueId()).thenReturn(playerId);
        BukkitTask warmup = mock(BukkitTask.class);
        var constructor = Class.forName(module.getClass().getName() + "$PendingTeleport")
                .getDeclaredConstructor(BukkitTask.class, BukkitTask.class, Location.class,
                        DestinationTeleport.Preload.class);
        constructor.setAccessible(true);
        pending.put(playerId, constructor.newInstance(warmup, null, new Location(mock(World.class), 0, 70, 0),
                new DestinationTeleport(plugin).preload(null)));

        EntityDamageEvent event = mock(EntityDamageEvent.class);
        when(event.getEntity()).thenReturn(player);
        when(event.getFinalDamage()).thenReturn(finalDamage);
        if (module instanceof ShotzokHomesPlugin homes) {
            homes.onDamage(event);
        } else {
            ((ShotzokSpawnPlugin) module).onDamage(event);
        }

        assertEquals(!cancels, pending.containsKey(playerId));
        verify(warmup, times(cancels ? 1 : 0)).cancel();
    }

    private static void move(Object module, PlayerMoveEvent event) {
        if (module instanceof ShotzokHomesPlugin homes) {
            homes.onMove(event);
        } else {
            ((ShotzokSpawnPlugin) module).onMove(event);
        }
    }
}
