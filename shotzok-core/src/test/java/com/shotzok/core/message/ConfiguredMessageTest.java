package com.shotzok.core.message;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.io.IOException;
import java.util.Map;
import net.kyori.adventure.text.Component;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

class ConfiguredMessageTest {
    @Test
    void readsLegacyScalarWithFeatureFallback() throws Exception {
        YamlConfiguration yaml = yaml("messages:\n  saved: \"&aSaved.\"\n");

        ConfiguredMessage result = ConfiguredMessageAdapter.read(
                yaml, "messages.saved", MessageDelivery.ACTION_BAR);

        assertEquals("&aSaved.", result.text());
        assertEquals(MessageDelivery.ACTION_BAR, result.delivery());
    }

    @Test
    void readsCurrentMappingWithoutDeliveryUsingFallback() throws Exception {
        YamlConfiguration yaml = yaml("messages:\n  saved:\n    text: \"&aSaved.\"\n");

        assertEquals(
                MessageDelivery.CHAT,
                ConfiguredMessageAdapter.read(
                        yaml, "messages.saved", MessageDelivery.CHAT).delivery());
    }

    @Test
    void readsCanonicalMappingAndRejectsUnknownDelivery() throws Exception {
        YamlConfiguration valid = yaml("messages:\n  saved:\n"
                + "    text: \"&aSaved.\"\n    delivery: DISABLED\n");
        assertEquals(
                MessageDelivery.DISABLED,
                ConfiguredMessageAdapter.read(
                        valid, "messages.saved", MessageDelivery.CHAT).delivery());

        YamlConfiguration invalid = yaml("messages:\n  saved:\n"
                + "    text: \"&aSaved.\"\n    delivery: TITLE\n");
        assertThrows(
                IOException.class,
                () -> ConfiguredMessageAdapter.read(
                        invalid, "messages.saved", MessageDelivery.CHAT));
    }

    @Test
    void blankAndDisabledMessagesSendNoPacket() {
        Player player = mock(Player.class);

        ConfiguredMessageDispatcher.send(
                player,
                new ConfiguredMessage("", MessageDelivery.CHAT),
                Map.of());
        ConfiguredMessageDispatcher.send(
                player,
                new ConfiguredMessage("&aVisible", MessageDelivery.DISABLED),
                Map.of());

        verify(player, never()).sendMessage(any(Component.class));
        verify(player, never()).sendActionBar(any(Component.class));
        assertFalse(new ConfiguredMessage(" ", MessageDelivery.CHAT).sendsPacket());
    }

    @Test
    void legacyEmptyScalarRemainsReadableAndSilent() throws Exception {
        YamlConfiguration yaml = yaml("messages:\n  optional: \"\"\n");

        ConfiguredMessage message = ConfiguredMessageAdapter.read(
                yaml, "messages.optional", MessageDelivery.CHAT);

        assertEquals("", message.text());
        assertEquals(MessageDelivery.CHAT, message.delivery());
        assertFalse(message.sendsPacket());
        assertEquals("", message.prefixed("&8[Shotzok] ").text());
        assertFalse(message.prefixed("&8[Shotzok] ").sendsPacket());
    }

    @Test
    void chatPreferenceSuppressesChatOnly() {
        Player player = mock(Player.class);
        ConfiguredMessage chat = new ConfiguredMessage("Chat", MessageDelivery.CHAT);
        ConfiguredMessage actionBar = new ConfiguredMessage(
                "Status", MessageDelivery.ACTION_BAR);

        ConfiguredMessageDispatcher.send(player, chat, Map.of(), false);
        ConfiguredMessageDispatcher.send(player, actionBar, Map.of(), false);

        verify(player, never()).sendMessage(any(Component.class));
        verify(player).sendActionBar(any(Component.class));
        assertTrue(actionBar.sendsPacket());
    }

    @Test
    void consoleReceivesActionBarContentAsChat() {
        CommandSender console = mock(CommandSender.class);
        ConfiguredMessageDispatcher.send(
                console,
                new ConfiguredMessage("Status", MessageDelivery.ACTION_BAR),
                Map.of());
        verify(console).sendMessage(any(Component.class));
    }

    private static YamlConfiguration yaml(String raw) throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString(raw);
        return yaml;
    }
}
