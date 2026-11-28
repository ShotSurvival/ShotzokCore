package com.shotzok.discord;

import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.interactions.InteractionHook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DiscordLinkCommandTest {
    @TempDir Path directory;

    @Test void discordRepliesLinkedWithoutWaitingForMinecraftNotification() throws Exception {
        try (var fixture = new DiscordDeliveryTest.Fixture(directory)) {
            var bot = spy(fixture.module);
            doReturn(CompletableFuture.failedFuture(new IllegalStateException("Minecraft notification unavailable")))
                    .when(bot).main(any());
            UUID player = UUID.randomUUID();
            String code = bot.store.begin(player, 300).get();
            var event = mock(SlashCommandInteractionEvent.class, RETURNS_DEEP_STUBS);
            var hook = mock(InteractionHook.class);
            var reply = mock(net.dv8tion.jda.api.requests.restaction.WebhookMessageEditAction.class, RETURNS_SELF);
            when(hook.editOriginal(anyString())).thenReturn(reply);
            when(event.getGuild()).thenReturn(fixture.guild);
            when(event.getUser().getId()).thenReturn(DiscordStoreTest.USER);
            when(event.getUser().getName()).thenReturn("TestDiscordUser");
            when(event.getName()).thenReturn("link");
            when(event.getOption("code").getAsString()).thenReturn(code);
            var deferred = event.deferReply(true);
            doAnswer(invocation -> {
                Consumer<InteractionHook> callback = invocation.getArgument(0);
                callback.accept(hook); return null;
            }).when(deferred).queue(any());

            new DiscordCommands(bot).onSlashCommandInteraction(event);

            verify(hook, timeout(5000)).editOriginal(bot.renderer.message("linked"));
            assertEquals(player, bot.store.minecraft(DiscordStoreTest.USER).get());
            verify(bot, timeout(5000)).main(any());
            verify(hook, never()).editOriginal(bot.renderer.message("unavailable"));
            verify(event, never()).deferReply(false);
        }
    }
}
