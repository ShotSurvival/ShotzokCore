package com.shotzok.discord;

import net.kyori.adventure.text.event.ClickEvent;
import com.shotzok.core.StrictYamlConfigLoader;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DiscordUnlinkCommandTest {
    @TempDir Path directory;

    @Test void confirmationWorksImmediatelyOnlyForItsOwnerAndConsumesItsToken() throws Exception {
        try (var fixture = new DiscordDeliveryTest.Fixture(directory)) {
            var bot = spy(fixture.module);
            var yaml = StrictYamlConfigLoader.load(Path.of("src/main/resources/discord.yml")).yaml();
            yaml.set("enabled", true); yaml.set("guild-id", fixture.guild.getId());
            bot.config = DiscordConfig.read(yaml);
            doReturn(CompletableFuture.completedFuture(null)).when(bot).main(any());
            UUID id = UUID.randomUUID();
            bot.store.redeem(bot.store.begin(id, 300).get(), DiscordStoreTest.USER).get();
            Player player = player(id), other = player(UUID.randomUUID());

            bot.command(player, new String[]{"unlink"});
            var message = ArgumentCaptor.forClass(Component.class);
            verify(player).sendMessage(message.capture());
            String[] confirmation = ((ClickEvent.Payload.Text) message.getValue().clickEvent().payload()).value().substring("/discord ".length()).split(" ");

            bot.command(other, confirmation);
            assertEquals(DiscordStoreTest.USER, bot.store.discord(id).get());
            bot.command(player, confirmation);
            assertNull(bot.store.discord(id).get());
            assertThrows(IllegalStateException.class, () -> bot.interactions.get(confirmation[1], id.toString(), String.class, true));
        }
    }

    private static Player player(UUID id) {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(id);
        when(player.hasPermission("shotzokcore.discord.link")).thenReturn(true);
        return player;
    }
}
