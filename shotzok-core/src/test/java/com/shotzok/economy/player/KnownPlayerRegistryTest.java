package com.shotzok.economy.player;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.UUID;
import org.bukkit.OfflinePlayer;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

class KnownPlayerRegistryTest {
    @Test
    void bedrockPlayersCanBePaidAndLookedUp() {
        /*
         * Floodgate prefixes a Bedrock gamertag so it cannot collide with a
         * Java account. The Java-only name pattern refused that prefix, so
         * these players were never remembered and /pay and /bal reported them
         * as unknown - to them the commands simply did not work.
         */
        UUID bedrock = UUID.fromString("00000000-0000-0000-0000-0000000000b3");
        Server server = mock(Server.class);
        OfflinePlayer known = mock(OfflinePlayer.class);
        when(known.hasPlayedBefore()).thenReturn(true);
        when(known.getUniqueId()).thenReturn(bedrock);
        when(known.getName()).thenReturn(".noah");
        when(server.getOfflinePlayers()).thenReturn(new OfflinePlayer[]{known});
        when(server.getOnlinePlayers()).thenReturn(List.of());

        KnownPlayerRegistry registry = new KnownPlayerRegistry(server);
        registry.load();

        assertEquals(KnownPlayerRegistry.Status.EXACT, registry.resolve(".noah").status());
        assertEquals(bedrock, registry.resolve(".NOAH").identity().uuid());
        assertEquals(bedrock, registry.resolve(bedrock.toString()).identity().uuid());
        // The prefix is part of the name, not an optional decoration.
        assertEquals(KnownPlayerRegistry.Status.UNKNOWN, registry.resolve("noah").status());
    }

    @Test
    void resolvesOnlyExactLegitimateHistoryAndTracksNameChangesByUuid() {
        UUID uuid = UUID.fromString("00000000-0000-0000-0000-000000000111");
        Server server = mock(Server.class);
        OfflinePlayer known = mock(OfflinePlayer.class);
        when(known.hasPlayedBefore()).thenReturn(true);
        when(known.getUniqueId()).thenReturn(uuid);
        when(known.getName()).thenReturn("OldName");
        when(server.getOfflinePlayers()).thenReturn(new OfflinePlayer[]{known});
        when(server.getOnlinePlayers()).thenReturn(List.of());

        KnownPlayerRegistry registry = new KnownPlayerRegistry(server);
        registry.load();

        assertEquals(KnownPlayerRegistry.Status.EXACT, registry.resolve("oldname").status());
        assertEquals(uuid, registry.resolve("OLDNAME").identity().uuid());
        assertEquals(uuid, registry.resolve(uuid.toString()).identity().uuid());
        assertEquals(
                KnownPlayerRegistry.Status.UNKNOWN,
                registry.resolve(UUID.randomUUID().toString()).status());
        assertEquals(KnownPlayerRegistry.Status.UNKNOWN, registry.resolve("Old").status());
        assertEquals(KnownPlayerRegistry.Status.UNKNOWN, registry.resolve("NeverSeen").status());
        assertEquals(KnownPlayerRegistry.Status.UNKNOWN, registry.resolve("../bad").status());

        registry.remember(uuid, "NewName");
        assertEquals(KnownPlayerRegistry.Status.UNKNOWN, registry.resolve("OldName").status());
        assertEquals(uuid, registry.resolve("newname").identity().uuid());
    }

    @Test
    void suggestionsExposeOnlineExactNamesOnly() {
        Server server = mock(Server.class);
        Player alpha = mock(Player.class);
        when(alpha.getName()).thenReturn("Alpha");
        when(alpha.getUniqueId()).thenReturn(UUID.randomUUID());
        when(server.getOfflinePlayers()).thenReturn(new OfflinePlayer[0]);
        doReturn(List.of(alpha)).when(server).getOnlinePlayers();

        KnownPlayerRegistry registry = new KnownPlayerRegistry(server);
        registry.load();

        assertEquals(List.of("Alpha"), registry.onlineSuggestions("al"));
        assertTrue(registry.onlineSuggestions("zz").isEmpty());
    }
}
