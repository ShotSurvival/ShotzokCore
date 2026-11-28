package com.shotzok.core;

import static org.mockito.Mockito.*;

import org.bukkit.World;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;

class ChunkTicketRegistryTest {
    @Test
    void overlappingRtpAndChestOwnersKeepOneTicketUntilBothRelease() {
        Plugin plugin = mock(Plugin.class);
        World world = mock(World.class);
        when(world.addPluginChunkTicket(2, -3, plugin)).thenReturn(true);
        ChunkTicketRegistry registry = new ChunkTicketRegistry(plugin);
        Object rtp = new Object();
        Object chest = new Object();
        registry.retain(world, 2, -3, rtp);
        registry.retain(world, 2, -3, chest);
        registry.retain(world, 2, -3, chest); // Repeated settlement batches are idempotent.
        verify(world).addPluginChunkTicket(2, -3, plugin);
        registry.release(rtp);
        verify(world, never()).removePluginChunkTicket(2, -3, plugin);
        registry.release(chest);
        registry.release(chest);
        registry.close();
        verify(world).removePluginChunkTicket(2, -3, plugin);
    }

    @Test
    void closingReleasesOwnedTicketsAndPreservesPreexistingTickets() {
        Plugin plugin = mock(Plugin.class);
        World world = mock(World.class);
        when(world.addPluginChunkTicket(0, 0, plugin)).thenReturn(true);
        ChunkTicketRegistry registry = new ChunkTicketRegistry(plugin);
        Object owner = new Object();
        registry.retain(world, 0, 0, owner);
        registry.retain(world, 1, 0, owner);
        registry.close();
        registry.close();
        verify(world).removePluginChunkTicket(0, 0, plugin);
        verify(world, never()).removePluginChunkTicket(1, 0, plugin);
    }
}
