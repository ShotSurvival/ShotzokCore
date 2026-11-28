package com.shotzok.bounty;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.shotzok.economy.player.KnownPlayerRegistry;
import java.util.List;
import java.util.UUID;
import org.bukkit.OfflinePlayer;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Bounty targets resolve case-insensitively from local server history only.
 *
 * <p>No Mojang or other network profile lookup is involved anywhere in this path.</p>
 */
class BountyTargetResolutionTest {
    private static final UUID NOTCH_ID = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private static final UUID ONLINE_ID = UUID.fromString("00000000-0000-0000-0000-00000000000b");

    private Server server;
    private KnownPlayerRegistry registry;

    @BeforeEach
    void setUp() {
        server = mock(Server.class);
        OfflinePlayer notch = mock(OfflinePlayer.class);
        when(notch.getName()).thenReturn("Notch");
        when(notch.getUniqueId()).thenReturn(NOTCH_ID);
        when(notch.hasPlayedBefore()).thenReturn(true);

        Player online = mock(Player.class);
        when(online.getName()).thenReturn("OnlineOne");
        when(online.getUniqueId()).thenReturn(ONLINE_ID);

        when(server.getOfflinePlayers()).thenReturn(new OfflinePlayer[] {notch});
        doReturnOnline(online);

        registry = new KnownPlayerRegistry(server);
        registry.load();
    }

    @SuppressWarnings("unchecked")
    private void doReturnOnline(Player online) {
        when((java.util.Collection<Player>) server.getOnlinePlayers())
                .thenReturn(List.of(online));
    }

    @Test
    @DisplayName("an offline player who has joined before resolves exactly")
    void offlinePlayerResolves() {
        KnownPlayerRegistry.Resolution resolution = registry.resolve("Notch");

        assertEquals(KnownPlayerRegistry.Status.EXACT, resolution.status());
        assertEquals(NOTCH_ID, resolution.identity().uuid());
        assertEquals("Notch", resolution.identity().name());
    }

    @Test
    @DisplayName("resolution ignores case")
    void resolutionIsCaseInsensitive() {
        for (String input : List.of("notch", "NOTCH", "NoTcH")) {
            KnownPlayerRegistry.Resolution resolution = registry.resolve(input);
            assertEquals(KnownPlayerRegistry.Status.EXACT, resolution.status(), input);
            assertEquals(NOTCH_ID, resolution.identity().uuid(), input);
        }
    }

    @Test
    @DisplayName("an online player resolves too")
    void onlinePlayerResolves() {
        assertEquals(ONLINE_ID, registry.resolve("onlineone").identity().uuid());
    }

    @Test
    @DisplayName("an unknown player fails rather than triggering a lookup")
    void unknownPlayerFails() {
        assertEquals(KnownPlayerRegistry.Status.UNKNOWN, registry.resolve("Herobrine").status());
        assertEquals(KnownPlayerRegistry.Status.UNKNOWN, registry.resolve("").status());
        assertEquals(KnownPlayerRegistry.Status.UNKNOWN,
                registry.resolve("this-name-is-not-valid!").status());
        assertEquals(KnownPlayerRegistry.Status.UNKNOWN,
                registry.resolve("WayTooLongPlayerNameHere").status());
    }

    @Test
    @DisplayName("a UUID resolves to its remembered identity")
    void uuidResolves() {
        assertEquals(NOTCH_ID, registry.resolve(NOTCH_ID.toString()).identity().uuid());
        assertEquals(KnownPlayerRegistry.Status.UNKNOWN,
                registry.resolve(UUID.randomUUID().toString()).status());
    }

    @Test
    @DisplayName("a newly joined player becomes resolvable immediately")
    void newlyJoinedPlayerIsRemembered() {
        UUID fresh = UUID.randomUUID();

        registry.remember(fresh, "Freshly");

        assertEquals(fresh, registry.resolve("freshly").identity().uuid());
        assertTrue(registry.knownSuggestions("fre", 10).contains("Freshly"));
    }

    @Test
    @DisplayName("suggestions stay bounded")
    void suggestionsAreBounded() {
        for (int index = 0; index < 200; index++) {
            registry.remember(UUID.randomUUID(), String.format("Bulk%03d", index));
        }

        assertEquals(5, registry.knownSuggestions("Bulk", 5).size());
    }
}
