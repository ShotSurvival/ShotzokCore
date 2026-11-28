package com.shotzok.economy.auction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.UUID;
import org.bukkit.OfflinePlayer;
import org.bukkit.Server;
import org.junit.jupiter.api.Test;

class AuctionSellerNameCacheTest {
    private static final String UNKNOWN = "Unknown seller";

    @Test
    void exactOfflineBedrockSellerFiltersAllTheirItemsAndPreservesSort() {
        UUID seller = UUID.randomUUID();
        Server server = mock(Server.class);
        OfflinePlayer historical = offline(seller, ".Noah");
        when(server.getOfflinePlayers()).thenReturn(new OfflinePlayer[]{historical});
        when(server.getOnlinePlayers()).thenReturn(List.of());
        AuctionSellerNameCache cache = new AuctionSellerNameCache(server);
        cache.load();
        AuctionSearchParser parser = new AuctionSearchParser(64, 8, java.util.Map.of());
        AuctionIndexedListing stone = listing(seller, "stone", 100);
        AuctionIndexedListing diamond = listing(seller, "diamond", 300);
        AuctionIndexedListing other = listing(UUID.randomUUID(), "stone", 50);
        AuctionSearchIndex index = new AuctionSearchIndex(100);
        index.replace(List.of(stone, diamond, other));

        AuctionSearchQuery query = cache.query(".nOaH", parser);
        assertEquals(".Noah", query.source());
        assertEquals(List.of(stone, diamond), index.query(query, AuctionListingSort.LOWEST_PRICE));
        assertEquals(List.of(diamond, stone), index.query(query, AuctionListingSort.HIGHEST_PRICE));
        assertEquals(List.of(other, stone), index.query(cache.query("stone", parser), AuctionListingSort.LOWEST_PRICE));
        assertNull(cache.query("unknown", parser).sellerId());
    }

    @Test
    void ambiguousNamesFailClosedAndRenamesRemoveTheOldLookup() {
        AuctionSellerNameCache cache = new AuctionSellerNameCache(mock(Server.class));
        AuctionSearchParser parser = new AuctionSearchParser(64, 8, java.util.Map.of());
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        cache.remember(first, "Alex");
        cache.remember(second, "alex");
        assertThrows(IllegalArgumentException.class, () -> cache.query("ALEX", parser));
        cache.remember(second, "Taylor");
        assertEquals(first, cache.query("alex", parser).sellerId());
        assertEquals(second, cache.query("taylor", parser).sellerId());
        cache.remember(first, "Sam");
        assertNull(cache.query("alex", parser).sellerId());
    }

    private static AuctionIndexedListing listing(UUID seller, String material, long cents) {
        return new AuctionIndexedListing(UUID.randomUUID(), 1, seller,
                com.shotzok.economy.money.MoneyAmount.ofCents(cents), cents,
                java.time.Instant.ofEpochMilli(cents), "minecraft:" + material, 1,
                java.util.Set.of(material), java.util.Set.of(), java.util.Map.of(), List.of());
    }

    @Test
    void aBedrockSellerIsNamedRatherThanUnknown() {
        /*
         * The reported symptom: every Bedrock listing showed "Unknown seller".
         * remember() silently refused the Floodgate prefix, so no name was
         * ever cached and resolve() fell through to the configured fallback -
         * with nothing logged anywhere to say why.
         */
        UUID bedrock = UUID.fromString("00000000-0000-0000-0000-0000000000b3");
        AuctionSellerNameCache cache = new AuctionSellerNameCache(mock(Server.class));

        cache.remember(bedrock, ".noah");

        assertEquals(".noah", cache.resolve(bedrock, UNKNOWN));
    }

    @Test
    void serverHistoryPicksUpBothClientTypes() {
        UUID java = UUID.fromString("00000000-0000-0000-0000-00000000000a");
        UUID bedrock = UUID.fromString("00000000-0000-0000-0000-0000000000b3");
        // Built before the stubbing below: mock() inside a when(...) argument
        // makes Mockito think the outer stubbing was left unfinished.
        OfflinePlayer[] history = {
                offline(java, "NoaxhYT"), offline(bedrock, ".noah")};
        Server server = mock(Server.class);
        when(server.getOfflinePlayers()).thenReturn(history);
        when(server.getOnlinePlayers()).thenReturn(List.of());

        AuctionSellerNameCache cache = new AuctionSellerNameCache(server);
        cache.load();

        assertEquals("NoaxhYT", cache.resolve(java, UNKNOWN));
        assertEquals(".noah", cache.resolve(bedrock, UNKNOWN));
    }

    @Test
    void anUnrecognisableNameIsStillRefused() {
        // This name is rendered into a GUI, so widening it by one prefix
        // character must not have opened it to anything else.
        UUID id = UUID.fromString("00000000-0000-0000-0000-00000000000c");
        AuctionSellerNameCache cache = new AuctionSellerNameCache(mock(Server.class));

        cache.remember(id, "&cFake Seller");
        cache.remember(id, "..doubled");
        cache.remember(id, null);

        assertEquals(UNKNOWN, cache.resolve(id, UNKNOWN));
    }

    private static OfflinePlayer offline(UUID uuid, String name) {
        OfflinePlayer player = mock(OfflinePlayer.class);
        when(player.hasPlayedBefore()).thenReturn(true);
        when(player.getUniqueId()).thenReturn(uuid);
        when(player.getName()).thenReturn(name);
        return player;
    }
}
