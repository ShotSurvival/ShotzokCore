package com.shotzok.core.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class InventoryGhostSyncTest {
    private final List<Runnable> pending = new ArrayList<>();
    private final Plugin plugin = mock(Plugin.class);

    private InventoryGhostSync sync() {
        Server server = mock(Server.class);
        BukkitScheduler scheduler = mock(BukkitScheduler.class);
        when(plugin.getServer()).thenReturn(server);
        when(server.getScheduler()).thenReturn(scheduler);
        doAnswer(invocation -> {
            pending.add(invocation.getArgument(1));
            return null;
        }).when(scheduler).runTask(eq(plugin), any(Runnable.class));
        return new InventoryGhostSync(plugin);
    }

    private static Player onlinePlayer() {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.isOnline()).thenReturn(true);
        return player;
    }

    private static InventoryClickEvent click(Player player, boolean cancelled) {
        InventoryClickEvent event = mock(InventoryClickEvent.class);
        when(event.getWhoClicked()).thenReturn(player);
        when(event.isCancelled()).thenReturn(cancelled);
        return event;
    }

    private void runPendingTick() {
        List<Runnable> due = List.copyOf(pending);
        pending.clear();
        due.forEach(Runnable::run);
    }

    @Test
    void aCancelledClickResyncsTheClient() {
        InventoryGhostSync ghostSync = sync();
        Player player = onlinePlayer();

        ghostSync.onClick(click(player, true));
        runPendingTick();

        verify(player, times(1)).updateInventory();
    }

    @Test
    void anAllowedClickIsLeftAlone() {
        InventoryGhostSync ghostSync = sync();
        Player player = onlinePlayer();

        ghostSync.onClick(click(player, false));
        runPendingTick();

        verify(player, never()).updateInventory();
    }

    @Test
    void spamClickingCostsOneResyncPerTick() {
        InventoryGhostSync ghostSync = sync();
        Player player = onlinePlayer();

        for (int attempt = 0; attempt < 25; attempt++) {
            ghostSync.onClick(click(player, true));
        }
        assertEquals(1, pending.size(), "one resync should be queued per tick");
        runPendingTick();
        verify(player, times(1)).updateInventory();

        // The next tick is allowed to resync again.
        ghostSync.onClick(click(player, true));
        runPendingTick();
        verify(player, times(2)).updateInventory();
    }

    @Test
    void aPlayerWhoLoggedOutBeforeTheTickIsSkipped() {
        InventoryGhostSync ghostSync = sync();
        Player player = onlinePlayer();

        ghostSync.onClick(click(player, true));
        when(player.isOnline()).thenReturn(false);
        runPendingTick();

        verify(player, never()).updateInventory();
    }

    @Test
    void separatePlayersEachGetTheirOwnResync() {
        InventoryGhostSync ghostSync = sync();
        Player first = onlinePlayer();
        Player second = onlinePlayer();

        ghostSync.onClick(click(first, true));
        ghostSync.onClick(click(second, true));
        assertEquals(2, pending.size());
        runPendingTick();

        verify(first, times(1)).updateInventory();
        verify(second, times(1)).updateInventory();
    }
}
