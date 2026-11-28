package com.shotzok.events;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.*;
import java.util.logging.Logger;
import org.bukkit.*;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.damage.DamageSource;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;

class EventFeatureTest {
    @BeforeAll static void bootstrap() { PaperRegistryTestBootstrap.install(); }
    @TempDir Path directory;

    @Test void liveDeathDropsEventLootCreditsAKillAndPreservesSurvivalSnapshot() throws Exception {
        Fixture f = new Fixture(directory);
        List<ItemStack> loot = new ArrayList<>(List.of(mock(ItemStack.class)));
        PlayerDeathEvent death = mock(PlayerDeathEvent.class);
        DamageSource source = mock(DamageSource.class);
        when(source.getCausingEntity()).thenReturn(f.winner);
        when(death.getEntity()).thenReturn(f.loser);
        when(death.getDrops()).thenReturn(loot);
        when(death.getDamageSource()).thenReturn(source);
        try (var bukkit = mockStatic(Bukkit.class)) {
            f.bind(bukkit);
            f.manager.onDeath(death);
            verify(death).setKeepInventory(false);
            assertEquals(1, loot.size());
            assertEquals(1, f.active.kills(f.winner.getUniqueId()));
            assertEquals(1, f.active.participantCount());
            assertSame(f.snapshot, map(f.manager, "snapshots").get(f.loser.getUniqueId()));
            invoke(f.manager, "finishDeathRestore", new Class<?>[] {Player.class, int.class}, f.loser, 2);
            verify(f.loser).setGameMode(GameMode.SPECTATOR);
            assertTrue(f.manager.isSpectating(f.loser));
            verify(f.snapshot, never()).restore(any());
            assertTrue(f.manager.ownsInventory(f.loser.getUniqueId()));
            f.manager.onDeath(death);
            assertEquals(1, f.active.kills(f.winner.getUniqueId()), "duplicate deaths cannot count twice");
        }
    }

    @Test void winnerCelebrationRetainsArenaAndRestoreUntilItsDeadline() throws Exception {
        Fixture f = new Fixture(directory);
        f.active.removeParticipant(f.loser.getUniqueId());
        try (var bukkit = mockStatic(Bukkit.class)) {
            f.bind(bukkit);
            invoke(f.manager, "checkForWinners", new Class<?>[0]);
            assertEquals(EventPhase.FINISHING, f.active.phase());
            assertFalse((boolean) get(f.manager, "stopRequested"));
            assertTrue((long) get(f.manager, "celebrationEndsAtMillis") > System.currentTimeMillis());
            verify(f.winner).showTitle(any(net.kyori.adventure.title.Title.class));
            verify(f.winner, never()).teleportAsync(any());
            verify(f.snapshot, never()).restore(any());
        }
    }

    @Test void anExplosionCanCreditItsDetonatorAfterTheirOwnDeathInTheSameTick() throws Exception {
        Fixture f = new Fixture(directory);
        f.active.removeParticipant(f.winner.getUniqueId());
        DamageSource source = mock(DamageSource.class);
        when(source.getCausingEntity()).thenReturn(f.winner);
        PlayerDeathEvent death = mock(PlayerDeathEvent.class);
        when(death.getEntity()).thenReturn(f.loser);
        when(death.getDamageSource()).thenReturn(source);
        try (var bukkit = mockStatic(Bukkit.class)) {
            f.bind(bukkit); f.manager.onDeath(death);
            assertEquals(1, f.active.kills(f.winner.getUniqueId()));
            assertEquals(0, f.active.participantCount());
        }
    }

    @Test void eliminatedSpectatorsCanWatchButCannotEscapeOrReenterCombat() throws Exception {
        Fixture f = new Fixture(directory);
        ((Set<UUID>) get(f.manager, "eliminatedSpectators")).add(f.loser.getUniqueId());
        f.active.removeParticipant(f.loser.getUniqueId());
        PlayerTeleportEvent inside = mock(PlayerTeleportEvent.class);
        when(inside.getPlayer()).thenReturn(f.loser);
        when(inside.getTo()).thenReturn(new Location(f.world, 10, 65, 10));
        f.manager.onTeleport(inside);
        verify(inside, never()).setCancelled(true);
        World survival = mock(World.class); when(survival.getName()).thenReturn("world");
        when(inside.getTo()).thenReturn(new Location(survival, 10, 65, 10));
        f.manager.onTeleport(inside);
        verify(inside).setCancelled(true);
        PlayerGameModeChangeEvent mode = mock(PlayerGameModeChangeEvent.class);
        when(mode.getPlayer()).thenReturn(f.loser); when(mode.getNewGameMode()).thenReturn(GameMode.SURVIVAL);
        f.manager.onGameModeChange(mode);
        verify(mode).setCancelled(true);
        PlayerCommandPreprocessEvent command = mock(PlayerCommandPreprocessEvent.class);
        when(command.getPlayer()).thenReturn(f.loser); when(command.getMessage()).thenReturn("/kill");
        when(f.loser.hasPermission("shotzokcore.event.admin")).thenReturn(true);
        f.manager.onCommand(command);
        verify(command, never()).setCancelled(true);
    }

    @Test void borderControlsUseRadiusAndRejectExpansionAndNonFiniteNumbers() throws Exception {
        Fixture f = new Fixture(directory);
        WorldBorder border = mock(WorldBorder.class);
        when(f.world.getWorldBorder()).thenReturn(border); when(border.getSize()).thenReturn(200D);
        set(f.manager, "targetBorderRadius", 100D);
        CommandSender sender = mock(CommandSender.class);
        try (var bukkit = mockStatic(Bukkit.class)) {
            f.bind(bukkit);
            f.manager.changeBorder(sender, 20D, true, 5);
            verify(border).changeSize(160D, 100L);
            assertEquals(80D, get(f.manager, "targetBorderRadius"));
            f.manager.changeBorder(sender, 120D, false, 5);
            f.manager.changeBorder(sender, Double.NaN, true, 5);
            verify(border, times(1)).changeSize(anyDouble(), anyLong());
        }
    }

    private static final class Fixture {
        final ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        final ShotzokEventsPlugin module = mock(ShotzokEventsPlugin.class);
        final EventManager manager;
        final World world = mock(World.class);
        final Player winner = mock(Player.class), loser = mock(Player.class);
        final EventPlayerSnapshot snapshot = mock(EventPlayerSnapshot.class);
        final BukkitScheduler scheduler = mock(BukkitScheduler.class);
        final ActiveEvent active;
        Fixture(Path directory) throws Exception {
            when(plugin.getDataFolder()).thenReturn(directory.toFile());
            when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
            YamlConfiguration config = new YamlConfiguration(); config.set("celebration.fireworks.enabled", false);
            when(module.plugin()).thenReturn(plugin); when(module.config()).thenReturn(config);
            when(module.text(anyString())).thenCallRealMethod();
            when(module.text(anyString(), anyMap())).thenCallRealMethod();
            when(world.getName()).thenReturn("shotzok_event_features");
            when(world.getSpawnLocation()).thenReturn(new Location(world, 0, 65, 0));
            for (Player player : List.of(winner, loser)) {
                when(player.getUniqueId()).thenReturn(UUID.randomUUID());
                when(player.getName()).thenReturn(player == winner ? "Winner" : "Loser");
                when(player.getWorld()).thenReturn(world);
                when(player.getInventory()).thenReturn(mock(PlayerInventory.class));
            }
            when(world.getPlayers()).thenReturn(List.of(winner, loser));
            EventPreset preset = new EventPreset("features", "Features", "default", null, 100, 10, 60, 5, 10,
                    "default", 0, 10, 2, 1, true, true, true, 30, DisconnectPolicy.ELIMINATE, List.of());
            active = new ActiveEvent(preset, world.getName(), EventPhase.LIVE, 100L, 200L);
            active.addParticipant(winner.getUniqueId()); active.addParticipant(loser.getUniqueId());
            manager = new EventManager(module); set(manager, "active", active);
            set(manager, "runtimeStore", mock(EventRuntimeStore.class));
            map(manager, "snapshots").put(loser.getUniqueId(), snapshot);
            BukkitTask task = mock(BukkitTask.class); when(task.getTaskId()).thenReturn(10);
            when(scheduler.runTask(eq(plugin), any(Runnable.class))).thenReturn(task);
            when(scheduler.runTaskLater(eq(plugin), any(Runnable.class), anyLong())).thenReturn(task);
        }
        void bind(MockedStatic<Bukkit> bukkit) {
            bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
            bukkit.when(() -> Bukkit.getWorld(world.getName())).thenReturn(world);
            bukkit.when(() -> Bukkit.getPlayer(winner.getUniqueId())).thenReturn(winner);
            bukkit.when(() -> Bukkit.getPlayer(loser.getUniqueId())).thenReturn(loser);
        }
    }
    private static Object get(Object target, String name) throws Exception { Field f = target.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(target); }
    private static void set(Object target, String name, Object value) throws Exception { Field f = target.getClass().getDeclaredField(name); f.setAccessible(true); f.set(target, value); }
    private static Map<UUID, Object> map(Object target, String name) throws Exception { return (Map<UUID, Object>) get(target, name); }
    private static void invoke(Object target, String name, Class<?>[] types, Object... args) throws Exception { Method m = target.getClass().getDeclaredMethod(name, types); m.setAccessible(true); m.invoke(target, args); }
}
