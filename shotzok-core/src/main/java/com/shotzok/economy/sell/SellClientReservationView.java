package com.shotzok.economy.sell;

import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Immutable, packet-thread-safe projection of one open sell reservation.
 *
 * <p>The slots are hidden only on the client. The authoritative Bukkit
 * inventory remains unchanged until the durable sell saga enters escrow.</p>
 */
public record SellClientReservationView(
        UUID sessionId,
        int topInventorySize,
        Set<Integer> reservedPlayerSlots
) {
    public SellClientReservationView {
        Objects.requireNonNull(sessionId, "sessionId");
        if (topInventorySize <= 0 || topInventorySize % 9 != 0) {
            throw new IllegalArgumentException("Invalid sell inventory size.");
        }
        reservedPlayerSlots = Set.copyOf(Objects.requireNonNull(
                reservedPlayerSlots,
                "reservedPlayerSlots"));
        if (reservedPlayerSlots.stream().anyMatch(slot -> slot < 0 || slot >= 36)) {
            throw new IllegalArgumentException("Invalid reserved player slot.");
        }
    }
}
