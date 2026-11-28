package com.shotzok.core;

import static org.mockito.Mockito.*;
import java.util.UUID;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.junit.jupiter.api.Test;

class PlayerInventoryBarrierTest {
    @Test void pendingDeliveryCannotMoveItemsRunCommandsOrDieDuringReadBack() {
        Player player = mock(Player.class);
        UUID id = UUID.randomUUID();
        when(player.getUniqueId()).thenReturn(id);
        PlayerInventoryBarrier barrier = new PlayerInventoryBarrier(id::equals);
        var drop = mock(PlayerDropItemEvent.class);
        when(drop.getPlayer()).thenReturn(player);
        barrier.drop(drop);
        verify(drop).setCancelled(true);
        var swap = mock(PlayerSwapHandItemsEvent.class);
        when(swap.getPlayer()).thenReturn(player);
        barrier.swap(swap);
        verify(swap).setCancelled(true);
        var command = mock(PlayerCommandPreprocessEvent.class);
        when(command.getPlayer()).thenReturn(player);
        barrier.command(command);
        verify(command).setCancelled(true);
        var damage = mock(EntityDamageEvent.class);
        when(damage.getEntity()).thenReturn(player);
        barrier.damage(damage);
        verify(damage).setCancelled(true);
    }

    @Test void ordinaryPlayerActionsStayUnchanged() {
        var player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        var event = mock(PlayerDropItemEvent.class);
        when(event.getPlayer()).thenReturn(player);
        new PlayerInventoryBarrier(ignored -> false).drop(event);
        verify(event, never()).setCancelled(true);
    }

    @Test void onlyTheExplicitRecoveryTeleportMayCrossAHeldInventoryBarrier() {
        var player = mock(Player.class);
        UUID id = UUID.randomUUID();
        when(player.getUniqueId()).thenReturn(id);
        var event = mock(org.bukkit.event.player.PlayerTeleportEvent.class);
        when(event.getPlayer()).thenReturn(player);
        new PlayerInventoryBarrier(id::equals, id::equals).teleport(event);
        verify(event, never()).setCancelled(true);
        new PlayerInventoryBarrier(id::equals).teleport(event);
        verify(event).setCancelled(true);
    }
}
