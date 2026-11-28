package com.shotzok.discord;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.StrictYamlConfigLoader;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import net.dv8tion.jda.api.*;
import net.dv8tion.jda.api.entities.*;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.requests.restaction.*;
import net.dv8tion.jda.api.requests.ErrorResponse;
import net.dv8tion.jda.api.exceptions.ErrorResponseException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DiscordDeliveryTest {
    @TempDir Path directory;
    @Test void failedSendRemainsUnacknowledgedThenUpdatesSameMessageAndRecreatesOnlyIfDeleted() throws Exception {
        try (var fixture = new Fixture(directory)) {
            var module = fixture.module; String key = "dupe:1";
            var embed = module.renderer.caseEmbed(new DiscordCase("dupe", "1", 1, "OPEN", Map.of(), List.of()));
            when(fixture.send.submit()).thenReturn(CompletableFuture.failedFuture(new RuntimeException("offline")));
            assertThrows(ExecutionException.class, () -> module.publish(key, "dupes", "1", embed, List.of()).get());
            assertNull(module.store.delivery(key).get());
            when(fixture.send.submit()).thenReturn(CompletableFuture.completedFuture(fixture.message));
            module.publish(key, "dupes", "1", embed, List.of()).get();
            assertEquals(fixture.message.getId(), module.store.delivery(key).get().message());
            module.publish(key, "dupes", "1", embed, List.of()).get();
            verify(fixture.send, times(2)).submit();
            module.publish(key, "dupes", "2", embed, List.of()).get();
            verify(fixture.edit, times(1)).submit(); assertEquals("2", module.store.delivery(key).get().revision());
            var missing = mock(ErrorResponseException.class); when(missing.getErrorResponse()).thenReturn(ErrorResponse.UNKNOWN_MESSAGE);
            when(fixture.edit.submit()).thenReturn(CompletableFuture.failedFuture(missing));
            module.publish(key, "dupes", "3", embed, List.of()).get();
            verify(fixture.send, times(3)).submit();
            verify(fixture.send, atLeastOnce()).setAllowedMentions(List.of());
            verify(fixture.edit, atLeastOnce()).setAllowedMentions(List.of());
        }
    }
    @Test void publicStaffChannelAndMissingBotPermissionsFailBeforeSending() throws Exception {
        try (var fixture = new Fixture(directory)) {
            var module = fixture.module; var embed = module.renderer.embed("server", Map.of());
            when(fixture.publicRole.hasPermission(fixture.channel, Permission.VIEW_CHANNEL)).thenReturn(true);
            assertThrows(ExecutionException.class, () -> module.publish("dupe:1", "dupes", "1", embed, List.of()).get());
            verify(fixture.send, never()).submit();
            when(fixture.publicRole.hasPermission(fixture.channel, Permission.VIEW_CHANNEL)).thenReturn(false);
            when(fixture.self.hasPermission(fixture.channel, Permission.VIEW_CHANNEL, Permission.MESSAGE_SEND, Permission.MESSAGE_EMBED_LINKS)).thenReturn(false);
            assertThrows(ExecutionException.class, () -> module.publish("dupe:1", "dupes", "1", embed, List.of()).get());
            verify(fixture.send, never()).submit();
        }
    }
    static class Fixture implements AutoCloseable {
        final ShotzokDiscordModule module;
        final TextChannel channel = mock(TextChannel.class);
        final Guild guild = mock(Guild.class);
        final Role publicRole = mock(Role.class);
        final SelfMember self = mock(SelfMember.class);
        final Message message = mock(Message.class);
        final MessageCreateAction send = mock(MessageCreateAction.class, RETURNS_SELF);
        final MessageEditAction edit = mock(MessageEditAction.class, RETURNS_SELF);
        Fixture(Path directory) throws Exception {
            var plugin = mock(ShotzokCorePlugin.class); module = new ShotzokDiscordModule(plugin);
            var yaml = StrictYamlConfigLoader.load(Path.of("src/main/resources/discord.yml")).yaml();
            yaml.set("guild-id", "123456789012345670"); yaml.set("channels.dupes", "123456789012345671");
            module.config = DiscordConfig.read(yaml); module.renderer = new DiscordRenderer(module.config);
            module.jda = mock(JDA.class); module.available = true;
            when(module.jda.getStatus()).thenReturn(JDA.Status.CONNECTED);
            when(module.jda.getTextChannelById("123456789012345671")).thenReturn(channel);
            when(channel.getId()).thenReturn("123456789012345671"); when(channel.getGuild()).thenReturn(guild);
            when(guild.getId()).thenReturn("123456789012345670"); when(guild.getPublicRole()).thenReturn(publicRole); when(guild.getSelfMember()).thenReturn(self);
            when(self.hasPermission(channel, Permission.VIEW_CHANNEL, Permission.MESSAGE_SEND, Permission.MESSAGE_EMBED_LINKS)).thenReturn(true);
            when(message.getId()).thenReturn("123456789012345672");
            when(channel.sendMessageEmbeds(org.mockito.ArgumentMatchers.any(MessageEmbed.class))).thenReturn(send);
            when(channel.editMessageEmbedsById(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(MessageEmbed.class))).thenReturn(edit);
            when(send.submit()).thenReturn(CompletableFuture.completedFuture(message)); when(edit.submit()).thenReturn(CompletableFuture.completedFuture(message));
            module.store.open(directory).get();
        }
        @Override public void close() { module.onDisable(); }
    }
}
