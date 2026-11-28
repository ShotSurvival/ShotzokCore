package com.shotzok.settings;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.UUID;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

class ClientSupportTest {
    @Test
    void menuAndSettingsProtocolBoundaryRemainsUnchanged() {
        assertTrue(ClientSupport.defaultDialogProtocol() == 771);
        Fixture fixture = fixture();
        fixture.probe.protocol = 771;
        assertTrue(fixture.support.shouldUseDialog(fixture.player));

        fixture.probe.protocol = 770;
        assertFalse(fixture.support.shouldUseDialog(fixture.player));

        fixture.probe.protocol = null;
        assertTrue(fixture.support.shouldUseDialog(fixture.player));
    }

    @Test
    void bedrockIsResolvedBeforeDownstreamJavaProtocol() {
        Fixture fixture = fixture();
        fixture.probe.protocol = Integer.MAX_VALUE;
        fixture.probe.floodgate = true;

        assertTrue(fixture.support.capabilities(fixture.player).bedrock());
        assertFalse(fixture.support.shouldUseDialog(fixture.player));
    }

    @Test
    void disablingDialogsStillForcesExistingChestFallback() {
        Fixture fixture = fixture();
        fixture.yaml.set("client-support.dialogs.enabled", false);
        fixture.probe.protocol = Integer.MAX_VALUE;

        assertFalse(fixture.support.shouldUseDialog(fixture.player));
    }

    private static Fixture fixture() {
        ShotzokSettingsPlugin plugin = mock(ShotzokSettingsPlugin.class);
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("client-support.dialogs.enabled", true);
        yaml.set("client-support.dialogs.minimum-protocol", 771);
        when(plugin.getConfig()).thenReturn(yaml);
        Player player = mock(Player.class);
        UUID playerId = UUID.randomUUID();
        when(player.getUniqueId()).thenReturn(playerId);
        when(player.getName()).thenReturn("JavaPlayer");
        FakeProbe probe = new FakeProbe();
        return new Fixture(
                yaml, player, probe, new ClientSupport(plugin, probe));
    }

    private record Fixture(
            YamlConfiguration yaml,
            Player player,
            FakeProbe probe,
            ClientSupport support
    ) {
    }

    private static final class FakeProbe implements ClientSupport.ClientProbe {
        private boolean floodgate;
        private boolean geyser;
        private Integer protocol;

        @Override
        public boolean isFloodgatePlayer(UUID uuid) {
            return floodgate;
        }

        @Override
        public boolean isGeyserPlayer(UUID uuid) {
            return geyser;
        }

        @Override
        public Integer viaProtocol(UUID uuid) {
            return protocol;
        }
    }
}
