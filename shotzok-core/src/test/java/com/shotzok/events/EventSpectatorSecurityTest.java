package com.shotzok.events;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;

class EventSpectatorSecurityTest {
    @BeforeAll
    static void bootstrap() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void spectatingRoundTripRestoresLocationAndGameMode(@TempDir Path dataFolder)
            throws Exception {
        ShotzokEventsPlugin module = module(dataFolder);
        EventManager manager = new EventManager(module);
        World survival = world("world", 100D, 70D, 100D);
        World eventWorld = world("shotzok_event_spectator", 0D, 65D, 0D);
        set(manager, "active", active(eventWorld.getName()));

        UUID uuid = UUID.randomUUID();
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(uuid);
        when(player.getName()).thenReturn("SpectatingStaff");
        when(player.getWorld()).thenReturn(survival);
        when(player.getLocation()).thenReturn(new Location(
                survival, 12.5D, 72D, -4.5D, 90F, 10F));
        when(player.getGameMode()).thenReturn(GameMode.SURVIVAL);
        when(player.teleport(any(Location.class))).thenReturn(true);
        when(player.teleportAsync(any(Location.class)))
                .thenReturn(CompletableFuture.completedFuture(true));

        BukkitScheduler scheduler = immediateScheduler(module.plugin());
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getWorld(eventWorld.getName())).thenReturn(eventWorld);
            bukkit.when(() -> Bukkit.getWorld(survival.getName())).thenReturn(survival);
            bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);

            manager.spectate(player);
            assertTrue(manager.isSpectating(player));
            verify(player).setGameMode(GameMode.SPECTATOR);

            manager.leave(player);
            assertFalse(manager.isSpectating(player));
            verify(player).setGameMode(GameMode.SURVIVAL);
            verify(player).saveData();
        }
    }

    @Test
    void spectatorCannotEscapeWorldChangeModeOrRunOutsideCommands(
            @TempDir Path dataFolder
    ) throws Exception {
        ShotzokEventsPlugin module = module(dataFolder);
        EventManager manager = new EventManager(module);
        World eventWorld = world("shotzok_event_locked", 0D, 65D, 0D);
        World survival = world("world", 0D, 64D, 0D);
        set(manager, "active", active(eventWorld.getName()));

        UUID uuid = UUID.randomUUID();
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(uuid);
        when(player.hasPermission("shotzokcore.event.admin")).thenReturn(true);
        EventSpectatorSession session = new EventSpectatorSession(
                eventWorld.getName(),
                new EventReturnLocation("world", 1D, 65D, 1D, 0F, 0F),
                GameMode.SURVIVAL,
                false,
                false);
        spectators(manager).put(uuid, session);

        PlayerTeleportEvent escape = mock(PlayerTeleportEvent.class);
        when(escape.getPlayer()).thenReturn(player);
        when(escape.getFrom()).thenReturn(new Location(eventWorld, 0D, 66D, 0D));
        when(escape.getTo()).thenReturn(new Location(survival, 0D, 65D, 0D));
        manager.onTeleport(escape);
        verify(escape).setCancelled(true);

        PlayerTeleportEvent inside = mock(PlayerTeleportEvent.class);
        when(inside.getPlayer()).thenReturn(player);
        when(inside.getFrom()).thenReturn(new Location(eventWorld, 0D, 66D, 0D));
        when(inside.getTo()).thenReturn(new Location(eventWorld, 10D, 70D, 10D));
        manager.onTeleport(inside);
        verify(inside, never()).setCancelled(true);

        PlayerGameModeChangeEvent gameMode = mock(PlayerGameModeChangeEvent.class);
        when(gameMode.getPlayer()).thenReturn(player);
        when(gameMode.getNewGameMode()).thenReturn(GameMode.CREATIVE);
        manager.onGameModeChange(gameMode);
        verify(gameMode).setCancelled(true);

        PlayerCommandPreprocessEvent command = mock(PlayerCommandPreprocessEvent.class);
        when(command.getPlayer()).thenReturn(player);
        when(command.getMessage()).thenReturn("/spawn");
        manager.onCommand(command);
        verify(command).setCancelled(true);
    }

    @Test
    void commandRequiresPermissionButAlwaysAllowsAnExistingSessionToExit(
            @TempDir Path dataFolder
    ) throws Exception {
        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        when(plugin.getDataFolder()).thenReturn(dataFolder.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        ShotzokEventsPlugin module = new ShotzokEventsPlugin(plugin);
        EventManager manager = mock(EventManager.class);
        YamlConfiguration config = new YamlConfiguration();
        config.set("messages.no-permission", "Denied");
        set(module, "config", config);
        set(module, "eventManager", manager);

        Player denied = mock(Player.class);
        when(denied.hasPermission("shotzokcore.event.spectate"))
                .thenReturn(false);
        when(manager.isSpectating(denied)).thenReturn(false);
        module.onCommand(denied, new String[] {"spectate"});
        verify(manager, never()).spectate(denied);

        Player permitted = mock(Player.class);
        when(permitted.hasPermission("shotzokcore.event.spectate"))
                .thenReturn(true);
        module.onCommand(permitted, new String[] {"spectate"});
        verify(manager).spectate(permitted);

        Player exiting = mock(Player.class);
        when(exiting.hasPermission("shotzokcore.event.spectate"))
                .thenReturn(false);
        when(manager.isSpectating(exiting)).thenReturn(true);
        module.onCommand(exiting, new String[] {"spectate"});
        verify(manager).spectate(exiting);
    }

    private static ShotzokEventsPlugin module(Path dataFolder) {
        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        when(plugin.getDataFolder()).thenReturn(dataFolder.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        ShotzokEventsPlugin module = mock(ShotzokEventsPlugin.class);
        when(module.plugin()).thenReturn(plugin);
        when(module.config()).thenReturn(new YamlConfiguration());
        return module;
    }

    private static ActiveEvent active(String worldName) {
        return new ActiveEvent(
                new EventPreset(
                        "spectator-test", "Spectator Test", "plains", 1L,
                        100, 10, 60, 5, 10, "starter",
                        2, 50, 1, 300, false, true, true,
                        60, DisconnectPolicy.ELIMINATE, List.of()),
                worldName,
                EventPhase.LIVE,
                100L,
                200L);
    }

    private static World world(String name, double x, double y, double z) {
        World world = mock(World.class);
        when(world.getName()).thenReturn(name);
        when(world.getSpawnLocation()).thenReturn(new Location(world, x, y, z));
        return world;
    }

    private static BukkitScheduler immediateScheduler(ShotzokCorePlugin plugin) {
        BukkitScheduler scheduler = mock(BukkitScheduler.class);
        BukkitTask task = mock(BukkitTask.class);
        when(scheduler.runTask(eq(plugin), any(Runnable.class)))
                .thenAnswer(invocation -> {
                    invocation.getArgument(1, Runnable.class).run();
                    return task;
                });
        return scheduler;
    }

    @SuppressWarnings("unchecked")
    private static Map<UUID, EventSpectatorSession> spectators(EventManager manager)
            throws Exception {
        Field field = EventManager.class.getDeclaredField("spectators");
        field.setAccessible(true);
        return (Map<UUID, EventSpectatorSession>) field.get(manager);
    }

    private static void set(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
