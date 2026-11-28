package com.shotzok.discord;

import com.shotzok.core.StrictYamlConfigLoader;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.logging.Logger;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.MessageEmbed;
import net.dv8tion.jda.api.entities.channel.concrete.NewsChannel;
import net.dv8tion.jda.api.managers.Presence;
import org.bukkit.Bukkit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DiscordStatusDeliveryTest {
    @TempDir Path directory;

    @Test void publicAnnouncementChannelReceivesEachTransitionAndRedShutdown() throws Exception {
        try (var fixture = new DiscordDeliveryTest.Fixture(directory); var bukkit = mockStatic(Bukkit.class)) {
            var module = fixture.module;
            enableStatus(fixture);
            NewsChannel news = mock(NewsChannel.class);
            when(module.jda.getTextChannelById(fixture.channel.getId())).thenReturn(null);
            when(module.jda.getNewsChannelById(fixture.channel.getId())).thenReturn(news);
            when(news.getGuild()).thenReturn(fixture.guild);
            when(fixture.self.hasPermission(news, Permission.VIEW_CHANNEL, Permission.MESSAGE_SEND, Permission.MESSAGE_EMBED_LINKS)).thenReturn(true);
            when(fixture.publicRole.hasPermission(news, Permission.VIEW_CHANNEL)).thenReturn(true);
            when(news.sendMessageEmbeds(any(MessageEmbed.class))).thenReturn(fixture.send);

            module.loaded = false;
            module.refreshStatus(); // Startup is not advertised as playable.
            verify(fixture.send, never()).submit();
            module.loaded = true;
            module.refreshStatus();
            when(module.plugin.discordOnlineNames()).thenReturn(List.of("Tester"));
            module.refreshStatus(); // Joining must not produce another status announcement.
            when(module.plugin.discordMaintenance()).thenReturn(true);
            module.refreshStatus();
            module.refreshStatus(); // Already enabled.
            when(module.plugin.discordMaintenance()).thenReturn(false);
            module.refreshStatus();
            module.onDisable();

            var embeds = ArgumentCaptor.forClass(MessageEmbed.class);
            verify(news, times(4)).sendMessageEmbeds(embeds.capture());
            assertEquals(List.of(0x80FF00, 0x3498DB, 0x80FF00, 0xFF5555),
                    embeds.getAllValues().stream().map(MessageEmbed::getColorRaw).toList());
            assertEquals(List.of("Server Online", "Maintenance Enabled", "Server Online", "Server Offline"),
                    embeds.getAllValues().stream().map(MessageEmbed::getTitle).toList());
            verify(fixture.send, times(4)).setAllowedMentions(List.of());
            verify(fixture.edit, never()).submit();
        }
    }

    @Test void restartIsYellowAndWaitsForDeliveryBeforeDisconnecting() throws Exception {
        try (var fixture = new DiscordDeliveryTest.Fixture(directory); var bukkit = mockStatic(Bukkit.class)) {
            var module = fixture.module;
            enableStatus(fixture);
            module.refreshStatus();
            var sent = new CompletableFuture<net.dv8tion.jda.api.entities.Message>();
            when(fixture.send.submit()).thenReturn(sent);
            module.restarting = true;
            module.refreshStatus();
            var shutdown = CompletableFuture.runAsync(module::onDisable);
            assertThrows(TimeoutException.class, () -> shutdown.get(100, TimeUnit.MILLISECONDS));
            assertFalse(module.usable()); // Commands close immediately while the final REST send drains.
            verify(module.jda, never()).shutdownNow();
            sent.complete(fixture.message);
            shutdown.get(2, TimeUnit.SECONDS);
            var embeds = ArgumentCaptor.forClass(MessageEmbed.class);
            verify(fixture.channel, times(2)).sendMessageEmbeds(embeds.capture());
            assertEquals(0xFFF000, embeds.getAllValues().getLast().getColorRaw());
            verify(module.jda).shutdownNow();
        }
    }

    @Test void missingPermissionsFailWithoutPostingAndCanBeRetried() throws Exception {
        try (var fixture = new DiscordDeliveryTest.Fixture(directory); var bukkit = mockStatic(Bukkit.class)) {
            var module = fixture.module;
            enableStatus(fixture);
            when(fixture.self.hasPermission(fixture.channel, Permission.VIEW_CHANNEL, Permission.MESSAGE_SEND, Permission.MESSAGE_EMBED_LINKS)).thenReturn(false);
            module.refreshStatus();
            verify(fixture.send, never()).submit();
            when(fixture.self.hasPermission(fixture.channel, Permission.VIEW_CHANNEL, Permission.MESSAGE_SEND, Permission.MESSAGE_EMBED_LINKS)).thenReturn(true);
            module.statusAnnouncements.flush().get();
            verify(fixture.send).submit();
        }
    }

    private static void enableStatus(DiscordDeliveryTest.Fixture fixture) throws Exception {
        var module = fixture.module;
        var yaml = StrictYamlConfigLoader.load(Path.of("src/main/resources/discord.yml")).yaml();
        yaml.set("enabled", true); yaml.set("guild-id", fixture.guild.getId());
        yaml.set("channels.status", fixture.channel.getId());
        module.config = DiscordConfig.read(yaml); module.renderer = new DiscordRenderer(module.config);
        module.loaded = true;
        when(module.jda.getPresence()).thenReturn(mock(Presence.class));
        when(module.plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(Bukkit.getMinecraftVersion()).thenReturn("1.21.11");
        when(Bukkit.getMaxPlayers()).thenReturn(100);
    }
}
