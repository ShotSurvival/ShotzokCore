package com.shotzok.analytics;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.shotzok.core.ShotzokCorePlugin;
import java.util.List;
import java.util.UUID;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class AnalyticsMenuTest {
    @Test void playerInventoryClicksAndDragsCannotMoveItemsIntoTheDashboard() {
        var h = new Harness();
        when(h.click.getRawSlot()).thenReturn(60);
        h.menu.onClick(h.click);
        verify(h.click).setCancelled(true);
        verifyNoInteractions(h.scheduler);
        var drag = mock(InventoryDragEvent.class);
        when(drag.getView()).thenReturn(h.view);
        h.menu.onDrag(drag);
        verify(drag).setCancelled(true);
    }

    @Test void lostPermissionAndDifferentViewerCloseWithoutReadingAnotherReport() {
        for (boolean differentViewer : List.of(false, true)) {
            var h = new Harness();
            if (differentViewer) when(h.player.getUniqueId()).thenReturn(UUID.randomUUID());
            else when(h.player.hasPermission(ShotzokAnalyticsModule.VIEW_PERMISSION)).thenReturn(false);
            h.menu.onClick(h.click);
            verify(h.click).setCancelled(true); verify(h.player).closeInventory();
            verifyNoInteractions(h.scheduler);
            verify(h.analytics, never()).onCommand(any(), any());
        }
    }

    @Test void scheduledRefreshDoesNotReopenAMenuThePlayerHasClosed() {
        var h = new Harness();
        h.menu.onClick(h.click);
        var task = ArgumentCaptor.forClass(Runnable.class);
        verify(h.scheduler).runTask(eq(h.plugin), task.capture());
        when(h.inventory.getHolder(false)).thenReturn(null);
        task.getValue().run();
        verify(h.analytics, never()).onCommand(any(), any());
        verify(h.player, never()).openInventory(any(Inventory.class));
    }

    @Test void wrappingKeepsExplicitLinesAndDoesNotSplitUnicodeCharacters() {
        assertEquals(List.of("one two", "three", "", "four"), AnalyticsMenu.wrap("one two three\n\nfour", 7));
        String emoji = "\uD83D\uDD25";
        assertEquals(List.of(emoji.repeat(3), emoji.repeat(2)), AnalyticsMenu.wrap(emoji.repeat(5), 3));
        assertEquals(List.of(), AnalyticsMenu.wrap("", 56));
    }

    private static class Harness {
        final ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        final ShotzokAnalyticsModule analytics = mock(ShotzokAnalyticsModule.class);
        final Server server = mock(Server.class);
        final BukkitScheduler scheduler = mock(BukkitScheduler.class);
        final Inventory inventory = mock(Inventory.class);
        final InventoryView view = mock(InventoryView.class);
        final Player player = mock(Player.class);
        final InventoryClickEvent click = mock(InventoryClickEvent.class);
        final AnalyticsMenu menu = new AnalyticsMenu(plugin, analytics);

        Harness() {
            UUID owner = UUID.randomUUID();
            var holder = new AnalyticsMenu.Holder(owner, "7d", "overview", null);
            holder.actions.put(8, "refresh");
            when(plugin.getServer()).thenReturn(server); when(server.getScheduler()).thenReturn(scheduler);
            when(analytics.available()).thenReturn(true);
            when(player.getUniqueId()).thenReturn(owner); when(player.isOnline()).thenReturn(true);
            when(player.hasPermission(ShotzokAnalyticsModule.VIEW_PERMISSION)).thenReturn(true);
            when(player.getOpenInventory()).thenReturn(view);
            when(view.getTopInventory()).thenReturn(inventory); when(inventory.getHolder(false)).thenReturn(holder);
            when(click.getView()).thenReturn(view); when(click.getWhoClicked()).thenReturn(player);
            when(click.getRawSlot()).thenReturn(8);
        }
    }
}
