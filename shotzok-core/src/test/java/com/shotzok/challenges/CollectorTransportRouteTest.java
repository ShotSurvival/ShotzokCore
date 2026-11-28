package com.shotzok.challenges;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Set;
import java.util.UUID;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Container;
import org.bukkit.block.data.type.Hopper;
import org.bukkit.inventory.Inventory;
import org.junit.jupiter.api.Test;

class CollectorTransportRouteTest {
    @Test
    void findsOwnersThroughAChainOfHoppers() {
        Inventory inventory = mock(Inventory.class);
        Container holder = mock(Container.class);
        Block first = mock(Block.class);
        Block second = mock(Block.class);
        Block collector = mock(Block.class);
        Hopper firstData = hopper(BlockFace.DOWN);
        Hopper secondData = hopper(BlockFace.EAST);
        UUID owner = UUID.randomUUID();
        when(inventory.getHolder()).thenReturn(holder);
        when(holder.getBlock()).thenReturn(first);
        when(first.getBlockData()).thenReturn(firstData);
        when(first.getRelative(BlockFace.DOWN)).thenReturn(second);
        when(second.getBlockData()).thenReturn(secondData);
        when(second.getRelative(BlockFace.EAST)).thenReturn(collector);

        Set<UUID> result = CollectorTransportRoute.downstreamOwners(
                inventory,
                block -> block == collector ? Set.of(owner) : Set.of());

        assertEquals(Set.of(owner), result);
    }

    @Test
    void rejectsInventoriesThatDoNotFeedALinkedCollector() {
        Inventory inventory = mock(Inventory.class);
        Container holder = mock(Container.class);
        Block hopperBlock = mock(Block.class);
        Block ordinaryContainer = mock(Block.class);
        Hopper hopperData = hopper(BlockFace.DOWN);
        when(inventory.getHolder()).thenReturn(holder);
        when(holder.getBlock()).thenReturn(hopperBlock);
        when(hopperBlock.getBlockData()).thenReturn(hopperData);
        when(hopperBlock.getRelative(BlockFace.DOWN)).thenReturn(ordinaryContainer);

        assertTrue(CollectorTransportRoute.downstreamOwners(inventory, ignored -> Set.of()).isEmpty());
    }

    private Hopper hopper(BlockFace facing) {
        Hopper hopper = mock(Hopper.class);
        when(hopper.getFacing()).thenReturn(facing);
        return hopper;
    }
}
