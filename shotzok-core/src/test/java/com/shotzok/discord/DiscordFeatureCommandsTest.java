package com.shotzok.discord;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.StrictYamlConfigLoader;
import com.shotzok.economy.auction.AuctionPublicPage;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.entities.*;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.interactions.InteractionHook;
import net.dv8tion.jda.api.requests.restaction.WebhookMessageEditAction;
import net.dv8tion.jda.api.requests.restaction.interactions.ReplyCallbackAction;
import net.dv8tion.jda.api.requests.restaction.interactions.MessageEditCallbackAction;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class DiscordFeatureCommandsTest {
    @Test void staffIsPrivateAndEveryCategoryRefreshRechecksAccess() throws Exception {
        try (var f = new Fixture()) {
            doReturn(CompletableFuture.completedFuture(UUID.randomUUID())).when(f.bot).staffMember(f.actor);
            f.commands.onSlashCommandInteraction(f.slash("staff"));
            assertTrue(f.privateReply);
            String reports = f.button(":report");
            doReturn(CompletableFuture.completedFuture(new ShotzokDiscordModule.StaffCases(List.of(
                    new DiscordCase("report", "RPT-1", 1, "OPEN", Map.of("players", "Player", "category", "Cheating"), List.of())), false, 0)))
                    .when(f.bot).staffCases(f.actor, "report", 0, 0, 10);
            f.commands.onButtonInteraction(f.click(reports, f.actor));
            assertTrue(f.embed.getDescription().contains("RPT-1"));
            String refresh = f.button(":refresh"), open = f.button(":case-0");
            assertNotNull(open);
            doReturn(CompletableFuture.failedFuture(new IllegalStateException("no-permission")))
                    .when(f.bot).staffCases(f.actor, "report", 0, 0, 10);
            f.commands.onButtonInteraction(f.click(refresh, f.actor));
            verify(f.bot, times(2)).staffCases(f.actor, "report", 0, 0, 10);
            verify(f.hook).editOriginal(f.bot.renderer.message("no-permission"));
            // Another account cannot reuse the original staff session.
            var attacker = f.click(open, "123456789012345679");
            f.commands.onButtonInteraction(attacker);
            verify(attacker, never()).deferEdit();
            verify(f.bot, never()).caseData(anyString(), anyString());
        }
    }

    @Test void staffListsOnlyOpenCasesOfChosenTypeAndPaginatesAfterFiltering() throws Exception {
        try (var f = new Fixture()) {
            doReturn(CompletableFuture.completedFuture(new ShotzokDiscordModule.Actor(UUID.randomUUID(), f.actor, "Staff")))
                    .when(f.bot).authorize(f.actor, "report", false);
            doReturn(CompletableFuture.completedFuture(List.of(
                    entry("bug", "BUG-1", "OPEN"), entry("report", "RPT-closed", "RESOLVED"),
                    entry("report", "RPT-1", "OPEN"), entry("report", "RPT-2", "INVESTIGATING"))))
                    .when(f.bot).reports(null);
            var first = f.bot.staffCases(f.actor, "report", 0, 0, 1).get();
            assertEquals(List.of("RPT-1"), first.entries().stream().map(DiscordCase::id).toList());
            assertTrue(first.more());
            var second = f.bot.staffCases(f.actor, "report", 1, 0, 1).get();
            assertEquals(List.of("RPT-2"), second.entries().stream().map(DiscordCase::id).toList());
            assertFalse(second.more());
            doReturn(CompletableFuture.failedFuture(new IllegalStateException("no-permission")))
                    .when(f.bot).authorize(f.actor, "report", false);
            assertThrows(ExecutionException.class, () -> f.bot.staffCases(f.actor, "report", 0, 0, 1).get());
            verify(f.bot, times(2)).reports(null);
        }
    }

    @Test void auctionUsesPublicReadOnlyPagesAndOwnerBoundNavigation() throws Exception {
        try (var f = new Fixture()) {
            var row = Map.of("item", "@everyone **Sword**", "quantity", "1", "seller", "Seller", "price", "$5k", "seconds", "3660", "listing", "7");
            when(f.plugin.discordAuctions("", 0, 5)).thenReturn(CompletableFuture.completedFuture(new AuctionPublicPage(0, 2, List.of(row))));
            when(f.plugin.discordAuctions("", 1, 5)).thenReturn(CompletableFuture.completedFuture(new AuctionPublicPage(1, 2, List.of())));
            f.commands.onSlashCommandInteraction(f.slash("auction"));
            assertFalse(f.privateReply);
            assertEquals("Auction House", f.embed.getTitle());
            assertTrue(f.embed.getFields().getFirst().getValue().contains("**$5k**"));
            assertTrue(f.embed.getFields().getFirst().getValue().contains("Seller"));
            assertTrue(f.embed.getFields().getFirst().getValue().contains("1h 1m"));
            assertTrue(f.embed.getFields().getFirst().getName().contains("@\u200beveryone"));
            assertTrue(f.rows.stream().flatMap(rowButtons -> rowButtons.getButtons().stream()).allMatch(button -> button.getCustomId().startsWith("sc:page:")));
            String next = f.button(":next");
            f.commands.onButtonInteraction(f.click(next, f.actor));
            verify(f.plugin).discordAuctions("", 1, 5);
            assertEquals("No listings found", f.embed.getFields().getFirst().getName());
            verify(f.plugin, never()).discordBank();
            verify(f.bot, never()).authorize(anyString(), anyString(), anyBoolean());
            verify(f.edit, atLeastOnce()).setAllowedMentions(List.of());
        }
    }

    private static DiscordCase entry(String type, String id, String status) { return new DiscordCase(type, id, 1, status, Map.of(), List.of()); }

    static class Fixture implements AutoCloseable {
        final String actor = DiscordStoreTest.USER;
        final ShotzokCorePlugin plugin = mock(ShotzokCorePlugin.class);
        final ShotzokDiscordModule bot = spy(new ShotzokDiscordModule(plugin));
        final Guild guild = mock(Guild.class);
        final InteractionHook hook = mock(InteractionHook.class);
        final WebhookMessageEditAction<Message> edit = mock(WebhookMessageEditAction.class, RETURNS_SELF);
        final DiscordCommands commands;
        final DiscordStoreTest.MutableClock clock = new DiscordStoreTest.MutableClock();
        MessageEmbed embed;
        List<ActionRow> rows = List.of();
        boolean privateReply;
        Fixture() throws Exception {
            var yaml = StrictYamlConfigLoader.load(Path.of("src/main/resources/discord.yml")).yaml();
            yaml.set("guild-id", "123456789012345670");
            bot.config = DiscordConfig.read(yaml); bot.renderer = new DiscordRenderer(bot.config);
            var interactions = ShotzokDiscordModule.class.getDeclaredField("interactions"); interactions.setAccessible(true);
            interactions.set(bot, new DiscordInteractions(clock));
            doReturn(true).when(bot).usable();
            doAnswer(call -> { try { return CompletableFuture.completedFuture(((Supplier<?>) call.getArgument(0)).get()); }
                catch (Exception error) { return CompletableFuture.failedFuture(error); } }).when(bot).main(any());
            when(guild.getId()).thenReturn(bot.config.guild());
            when(hook.editOriginalEmbeds(any(MessageEmbed.class))).thenAnswer(call -> { embed = call.getArgument(0); return edit; });
            when(hook.editOriginal(anyString())).thenReturn(edit);
            when(edit.setComponents(anyCollection())).thenAnswer(call -> { rows = List.copyOf(call.getArgument(0)); return edit; });
            commands = new DiscordCommands(bot);
        }
        SlashCommandInteractionEvent slash(String name) {
            var event = mock(SlashCommandInteractionEvent.class); var user = mock(User.class);
            when(user.getId()).thenReturn(actor); when(event.getUser()).thenReturn(user);
            when(event.getGuild()).thenReturn(guild); when(event.getName()).thenReturn(name);
            var reply = mock(ReplyCallbackAction.class, RETURNS_SELF);
            when(event.deferReply(anyBoolean())).thenAnswer(call -> { privateReply = call.getArgument(0); return reply; });
            doAnswer(call -> { ((Consumer<InteractionHook>) call.getArgument(0)).accept(hook); return null; }).when(reply).queue(any(Consumer.class));
            return event;
        }
        ButtonInteractionEvent click(String id, String actor) {
            clock.millis += 5000;
            var event = mock(ButtonInteractionEvent.class); var user = mock(User.class);
            when(user.getId()).thenReturn(actor); when(event.getUser()).thenReturn(user);
            when(event.getGuild()).thenReturn(guild); when(event.getComponentId()).thenReturn(id);
            var reply = mock(ReplyCallbackAction.class, RETURNS_SELF); when(event.reply(anyString())).thenReturn(reply);
            var callback = mock(MessageEditCallbackAction.class, RETURNS_SELF); when(event.deferEdit()).thenReturn(callback);
            doAnswer(call -> { ((Consumer<InteractionHook>) call.getArgument(0)).accept(hook); return null; }).when(callback).queue(any(Consumer.class));
            return event;
        }
        String button(String suffix) { return rows.stream().flatMap(row -> row.getButtons().stream()).filter(button -> button.getCustomId().endsWith(suffix)).findFirst().orElseThrow().getCustomId(); }
        @Override public void close() { bot.onDisable(); }
    }
}
