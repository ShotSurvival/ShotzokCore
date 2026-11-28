package com.shotzok.core.ui;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.sell.PaperRegistryTestBootstrap;
import java.util.ArrayDeque;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class EconomyUiNavigationTest {
    @BeforeAll static void bootstrap() { PaperRegistryTestBootstrap.install(); }

    @ParameterizedTest
    @EnumSource(InventoryCloseEvent.Reason.class)
    void onlyPlayerCloseSchedulesReturn(InventoryCloseEvent.Reason reason) {
        try (Fixture f = new Fixture()) {
            when(f.event.getReason()).thenReturn(reason);
            f.schedule();
            assertEquals(reason == InventoryCloseEvent.Reason.PLAYER ? 1 : 0, f.tasks.size());
            if (!f.tasks.isEmpty()) f.tasks.remove().run();
            verify(f.action, times(reason == InventoryCloseEvent.Reason.PLAYER ? 1 : 0)).run();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"offline", "dead", "disabled", "invalidated", "new-menu"})
    void staleReturnNeverReplacesAnotherFlow(String cause) {
        try (Fixture f = new Fixture()) {
            f.schedule();
            switch (cause) {
                case "offline" -> when(f.player.isOnline()).thenReturn(false);
                case "dead" -> when(f.player.isDead()).thenReturn(true);
                case "disabled" -> when(f.plugin.isEnabled()).thenReturn(false);
                case "invalidated" -> f.requested.set(false);
                case "new-menu" -> when(f.inventory.getType()).thenReturn(InventoryType.CHEST);
            }
            f.tasks.remove().run();
            verifyNoInteractions(f.action);
            assertTrue(f.tasks.isEmpty());
        }
    }

    @Test void waitsForSafetyBarrierThenReturnsOnce() {
        try (Fixture f = new Fixture()) {
            f.ready.set(false);
            f.schedule();
            f.tasks.remove().run();
            verifyNoInteractions(f.action);
            assertEquals(1, f.tasks.size());
            f.ready.set(true);
            f.tasks.remove().run();
            verify(f.action).run();
            assertTrue(f.tasks.isEmpty());
        }
    }

    private static final class Fixture implements AutoCloseable {
        final ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        final Player player = mock(Player.class);
        final Inventory inventory = mock(Inventory.class);
        final InventoryCloseEvent event = mock(InventoryCloseEvent.class);
        final Runnable action = mock(Runnable.class);
        final AtomicBoolean requested = new AtomicBoolean(true);
        final AtomicBoolean ready = new AtomicBoolean(true);
        final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
        final org.mockito.MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);

        Fixture() {
            when(plugin.isEnabled()).thenReturn(true);
            when(player.isOnline()).thenReturn(true);
            InventoryView view = mock(InventoryView.class);
            when(player.getOpenInventory()).thenReturn(view);
            when(view.getTopInventory()).thenReturn(inventory);
            when(inventory.getType()).thenReturn(InventoryType.CRAFTING);
            when(event.getPlayer()).thenReturn(player);
            when(event.getReason()).thenReturn(InventoryCloseEvent.Reason.PLAYER);
            BukkitScheduler scheduler = mock(BukkitScheduler.class);
            bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
            when(scheduler.runTask(eq(plugin), any(Runnable.class)))
                    .thenAnswer(call -> { tasks.add(call.getArgument(1)); return null; });
            when(scheduler.runTaskLater(eq(plugin), any(Runnable.class), eq(1L)))
                    .thenAnswer(call -> { tasks.add(call.getArgument(1)); return null; });
        }

        void schedule() {
            EconomyUiNavigation.returnAfterPlayerClose(plugin, event, requested::get, ready::get, action);
        }
        @Override public void close() { bukkit.close(); }
    }
}
