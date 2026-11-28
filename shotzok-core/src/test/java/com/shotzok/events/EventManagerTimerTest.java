package com.shotzok.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;

class EventManagerTimerTest {
    @BeforeAll
    static void bootstrap() {
        PaperRegistryTestBootstrap.install();
    }

    @Test
    void joiningDeadlineKeepsTimerRunningForReadyCountdown(@TempDir Path dataFolder) throws Exception {
        ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        when(plugin.getDataFolder()).thenReturn(dataFolder.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getLogger("EventManagerTimerTest"));

        YamlConfiguration config = new YamlConfiguration();
        ShotzokEventsPlugin module = mock(ShotzokEventsPlugin.class);
        when(module.plugin()).thenReturn(plugin);
        when(module.config()).thenReturn(config);

        World world = mock(World.class);
        when(world.getSpawnLocation()).thenReturn(new Location(world, 0.5D, 64D, 0.5D));
        when(world.getWorldBorder()).thenReturn(mock(WorldBorder.class));
        BukkitScheduler scheduler = mock(BukkitScheduler.class);
        BukkitTask winnerCheck = mock(BukkitTask.class);
        when(winnerCheck.getTaskId()).thenReturn(77);
        when(scheduler.runTask(org.mockito.ArgumentMatchers.eq(plugin),
                org.mockito.ArgumentMatchers.any(Runnable.class)))
                .thenReturn(winnerCheck);

        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getWorld("event_timer_test")).thenReturn(world);
            bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);

            EventManager manager = new EventManager(module);
            ActiveEvent event = new ActiveEvent(
                    preset(),
                    "event_timer_test",
                    EventPhase.JOINING,
                    System.currentTimeMillis() - 1_000L,
                    System.currentTimeMillis() - 1L);
            event.addParticipant(UUID.randomUUID());
            setField(manager, "active", event);
            setField(manager, "timerTask", 42);

            var transitions = (java.util.Set<UUID>) field(manager, "transitions");
            transitions.add(event.participants().iterator().next());
            invoke(manager, "tickJoining");
            assertEquals(EventPhase.JOINING, event.phase(), "READY waits for the final lobby teleport to finish");
            transitions.clear();

            invoke(manager, "tickJoining");

            assertEquals(EventPhase.READY, event.phase());
            assertEquals(42, field(manager, "timerTask"),
                    "the repeating event timer must continue driving the READY countdown");

            setField(manager, "readyEndsAtMillis", System.currentTimeMillis() - 1L);
            invoke(manager, "tickReady");

            assertEquals(EventPhase.LIVE, event.phase(),
                    "the announced fight countdown must reach the actual fight");
            assertEquals(42, field(manager, "timerTask"),
                    "the same timer continues driving the LIVE phase");
        }
    }

    private static EventPreset preset() {
        return new EventPreset(
                "timer-test",
                "Timer Test",
                "default",
                null,
                100,
                10,
                60,
                5,
                10,
                "default",
                0,
                100,
                1,
                1,
                true,
                false,
                false,
                30,
                DisconnectPolicy.ELIMINATE,
                List.of());
    }

    private static void invoke(Object target, String methodName) throws Exception {
        Method method = target.getClass().getDeclaredMethod(methodName);
        method.setAccessible(true);
        method.invoke(target);
    }

    private static void setField(Object target, String fieldName, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static Object field(Object target, String fieldName) throws Exception {
        Field field = target.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        return field.get(target);
    }
}
