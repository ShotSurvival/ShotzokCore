package com.shotzok.economy.auction;

import com.shotzok.core.PlayerNames;
import com.shotzok.economy.player.KnownPlayerRegistry;
import java.util.List;
import java.util.UUID;
import org.bukkit.Server;

/** Local server-history cache only; it never performs a profile or network lookup. */
final class AuctionSellerNameCache {
    private final KnownPlayerRegistry players;

    AuctionSellerNameCache(Server server) {
        players = new KnownPlayerRegistry(server);
    }

    void load() {
        players.load();
    }

    void remember(UUID playerId, String name) {
        players.remember(playerId, name);
    }

    String resolve(UUID playerId, String fallback) {
        var result = players.resolve(playerId.toString());
        return result.status() == KnownPlayerRegistry.Status.EXACT ? result.identity().name() : fallback;
    }

    /** Exact known player names take precedence; all other input keeps the item-search grammar. */
    AuctionSearchQuery query(String input, AuctionSearchParser parser) {
        String name = input.strip();
        if (PlayerNames.valid(name)) {
            var result = players.resolve(name);
            if (result.status() == KnownPlayerRegistry.Status.AMBIGUOUS) {
                throw new IllegalArgumentException("Auction seller name is ambiguous.");
            }
            if (result.status() == KnownPlayerRegistry.Status.EXACT) {
                return new AuctionSearchQuery(result.identity().name(), List.of(), result.identity().uuid());
            }
        }
        return parser.parse(input);
    }
}
