package com.shotzok.core;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.Test;

class GuideFirstJoinReminderTest {
    @Test
    void startsOnlyForGenuinelyNewPlayers() {
        Player newPlayer = mock(Player.class);
        Player returningPlayer = mock(Player.class);
        when(returningPlayer.hasPlayedBefore()).thenReturn(true);

        assertTrue(GuideFirstJoinReminder.shouldStart(newPlayer, true));
        assertFalse(GuideFirstJoinReminder.shouldStart(returningPlayer, true));
        assertFalse(GuideFirstJoinReminder.shouldStart(newPlayer, false));
    }

    @Test
    void repeatsTheActionBarDuringTheConfiguredFirstMinute() {
        Plugin plugin = mock(Plugin.class);
        BukkitScheduler scheduler = mock(BukkitScheduler.class);
        BukkitTask task = mock(BukkitTask.class);
        Player player = mock(Player.class);
        when(player.isOnline()).thenReturn(true);
        List<Runnable> callbacks = new ArrayList<>();
        List<Long> delays = new ArrayList<>();
        when(scheduler.runTaskLater(eq(plugin), any(Runnable.class), anyLong())).thenAnswer(invocation -> {
            callbacks.add(invocation.getArgument(1));
            delays.add(invocation.getArgument(2));
            return task;
        });
        Component message = Component.text("Do /guide to get started");

        GuideFirstJoinReminder.schedule(plugin, scheduler, player, message, 40L, 1_200L, 40L);
        callbacks.getFirst().run();

        verify(player).sendActionBar(message);
        assertTrue(callbacks.size() >= 2);
        assertTrue(delays.stream().allMatch(delay -> delay == 40L));
    }

    @Test
    void stopsImmediatelyWhenTheNewPlayerLeaves() {
        Plugin plugin = mock(Plugin.class);
        BukkitScheduler scheduler = mock(BukkitScheduler.class);
        BukkitTask task = mock(BukkitTask.class);
        Player player = mock(Player.class);
        List<Runnable> callbacks = new ArrayList<>();
        when(scheduler.runTaskLater(eq(plugin), any(Runnable.class), anyLong())).thenAnswer(invocation -> {
            callbacks.add(invocation.getArgument(1));
            return task;
        });

        GuideFirstJoinReminder.schedule(
                plugin,
                scheduler,
                player,
                Component.text("guide"),
                40L,
                1_200L,
                40L);
        callbacks.getFirst().run();

        verify(player, never()).sendActionBar(any(Component.class));
        verify(scheduler).runTaskLater(eq(plugin), any(Runnable.class), eq(40L));
    }
}
