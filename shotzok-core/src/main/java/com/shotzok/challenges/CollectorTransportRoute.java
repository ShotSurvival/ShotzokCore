package com.shotzok.challenges;

import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

final class CollectorTransportRoute {
    private static final int MAXIMUM_HOPPER_CHAIN = 32;

    private CollectorTransportRoute() {
    }

    static Set<UUID> downstreamOwners(Inventory inventory, Function<Block, Set<UUID>> ownerLookup) {
        InventoryHolder holder = inventory.getHolder();
        if (!(holder instanceof BlockState state)) {
            return Set.of();
        }
        Block current = state.getBlock();
        for (int depth = 0; depth < MAXIMUM_HOPPER_CHAIN; depth++) {
            if (!(current.getBlockData() instanceof org.bukkit.block.data.type.Hopper hopper)) {
                return Set.of();
            }
            current = current.getRelative(hopper.getFacing());
            Set<UUID> owners = ownerLookup.apply(current);
            if (!owners.isEmpty()) {
                return Set.copyOf(owners);
            }
        }
        return Set.of();
    }
}
