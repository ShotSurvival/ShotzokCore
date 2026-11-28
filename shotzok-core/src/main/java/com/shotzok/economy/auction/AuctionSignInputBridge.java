package com.shotzok.economy.auction;

import java.util.UUID;
import java.util.function.BiConsumer;
import org.bukkit.entity.Player;

/**
 * A packet-only virtual sign used to collect one line of text.
 *
 * <p>Public so other ShotzokCore features can reuse the same fallback rather than growing a
 * second implementation; obtain one through {@link AuctionSignInputBridges}.</p>
 */
public interface AuctionSignInputBridge extends AutoCloseable {
    boolean open(
            Player player,
            UUID nonce,
            String initial,
            String prompt,
            BiConsumer<Player, String> submit);

    void cancel(UUID playerId, UUID nonce);

    @Override
    void close();
}
