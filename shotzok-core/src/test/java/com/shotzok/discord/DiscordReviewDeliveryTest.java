package com.shotzok.discord;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.core.StrictYamlConfigLoader;
import com.shotzok.updatebook.ShotzokUpdateBookPlugin;
import com.shotzok.updatebook.UpdateReview;
import com.shotzok.updatebook.UpdateReviewSettings;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.entities.*;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.requests.restaction.MessageCreateAction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DiscordReviewDeliveryTest {
    @TempDir Path directory;

    @Test void onlySuccessfulPostsAreMarkedAndAFailureStopsThePassUntilTheNextSync() throws Exception {
        List<UpdateReview> pending = List.of(review("UR-1", 5, "one"), review("UR-2", 4, "two"), review("UR-3", 0, "three"));
        Map<String, String> marked = new LinkedHashMap<>();
        List<String> attempted = new ArrayList<>();
        Set<String> failing = new HashSet<>(Set.of("UR-2"));
        var publish = (java.util.function.Function<UpdateReview, CompletableFuture<String>>) review -> {
            attempted.add(review.id());
            return failing.contains(review.id()) ? CompletableFuture.failedFuture(new IllegalStateException("offline"))
                    : CompletableFuture.completedFuture("msg-" + review.id());
        };
        java.util.function.BiFunction<String, String, CompletableFuture<Boolean>> mark = (id, message) -> {
            marked.put(id, message); return CompletableFuture.completedFuture(true);
        };

        assertThrows(ExecutionException.class, () -> DiscordReviewDelivery.deliver(pending, publish, mark).get());
        assertEquals(List.of("UR-1", "UR-2"), attempted, "the pass stops at the first failure");
        assertEquals(Map.of("UR-1", "msg-UR-1"), marked, "nothing is marked without a confirmed post");

        failing.clear(); attempted.clear();
        List<UpdateReview> retry = pending.stream().filter(review -> !marked.containsKey(review.id())).toList();
        assertEquals(2, DiscordReviewDelivery.deliver(retry, publish, mark).get());
        assertEquals(List.of("UR-2", "UR-3"), attempted);
        assertEquals(List.of("UR-1", "UR-2", "UR-3"), List.copyOf(marked.keySet()));
    }

    @Test void aSyncPassIsBounded() throws Exception {
        List<UpdateReview> backlog = new ArrayList<>();
        for (int i = 0; i < 25; i++) backlog.add(review("UR-" + i, 3, "text " + i));
        List<String> attempted = new ArrayList<>();
        int delivered = DiscordReviewDelivery.deliver(backlog, review -> {
            attempted.add(review.id()); return CompletableFuture.completedFuture("m");
        }, (id, message) -> CompletableFuture.completedFuture(true)).get();
        assertEquals(DiscordReviewDelivery.MAX_PER_SYNC, delivered);
        assertEquals(backlog.subList(0, DiscordReviewDelivery.MAX_PER_SYNC).stream().map(UpdateReview::id).toList(), attempted);
    }

    @Test void theEmbedEscapesMentionsAndMarkdownAndShowsStars() {
        UpdateReview review = new UpdateReview("UR-X", UUID.fromString("00000000-0000-0000-0000-000000000001"), "Cool_Guy",
                "2026-09-27", 4, "@everyone @here <@&123> <@456> **bold** [link](https://evil) `code`",
                Instant.parse("2026-09-27T10:00:00Z"), false, "");
        MessageEmbed embed = DiscordRenderer.reviewEmbed(review, UpdateReviewSettings.DiscordTexts.DEFAULTS);
        String description = embed.getDescription();
        assertFalse(description.contains("@everyone"));
        assertFalse(description.contains("@here"));
        assertFalse(description.contains("<@"));
        assertFalse(description.contains("**"));
        assertFalse(description.contains("[link]"));
        assertTrue(description.contains("\\*\\*bold\\*\\*"), description);
        assertEquals("Update review - 2026-09-27", embed.getTitle());
        assertEquals("Cool\\_Guy", embed.getFields().get(0).getValue());
        assertEquals("★★★★☆ (4/5)", embed.getFields().get(1).getValue());
        assertEquals(0x9ACD32, embed.getColorRaw());
        assertEquals("https://mc-heads.net/avatar/00000000-0000-0000-0000-000000000001/64", embed.getThumbnail().getUrl());
        assertEquals(Instant.parse("2026-09-27T10:00:00Z"), embed.getTimestamp().toInstant());
    }

    @Test void bareUrlsInvitesAndLineStartMarkdownAreDefanged() {
        String text = DiscordRenderer.literal("""
                # Big heading
                -# subtext
                - bullet
                1. first
                > quote
                visit https://evil.example/x and discord.gg/raid or DISCORDAPP.com/invite/abc
                mid-line # and 2. stay""");
        assertFalse(text.contains("https://"), text);
        assertTrue(text.contains("https:​//evil.example/x"), text);
        assertFalse(text.toLowerCase(Locale.ROOT).contains("discord.gg"), text);
        assertTrue(text.contains("discord​.gg/raid"), text);
        assertTrue(text.contains("DISCORDAPP​.com/invite/abc"), text);
        List<String> lines = text.lines().toList();
        assertEquals("\\# Big heading", lines.get(0));
        assertEquals("\\-# subtext", lines.get(1));
        assertEquals("\\- bullet", lines.get(2));
        assertEquals("1\\. first", lines.get(3));
        assertEquals("› quote", lines.get(4));
        assertEquals("mid-line # and 2. stay", lines.get(6), "only line starts are block syntax");

        UpdateReview review = new UpdateReview("UR-U", UUID.fromString("00000000-0000-0000-0000-000000000002"), "Steve",
                "2026-09-27", 3, "## free keys at discord.gg/abc", Instant.parse("2026-09-27T10:00:00Z"), false, "");
        var texts = new UpdateReviewSettings.DiscordTexts("Review %player%", "Player", "Rating", "", "",
                UpdateReviewSettings.DiscordTexts.DEFAULTS.colours(), "%rating%/5 %stars%", "Fallback");
        MessageEmbed embed = DiscordRenderer.reviewEmbed(review, texts);
        assertTrue(embed.getDescription().startsWith("\\##"), embed.getDescription());
        assertEquals("3/5 ★★★☆☆", embed.getFields().get(1).getValue());
    }

    @Test void unratedLongReviewsAreClippedAndAnEmptyAvatarHidesThePicture() {
        UpdateReview review = review("UR-L", 0, "z".repeat(5_000));
        var texts = new UpdateReviewSettings.DiscordTexts("Review %player%", "Player", "Rating", "", "",
                UpdateReviewSettings.DiscordTexts.DEFAULTS.colours());
        MessageEmbed embed = DiscordRenderer.reviewEmbed(review, texts);
        assertTrue(embed.getDescription().length() <= 4000);
        assertEquals(1, embed.getFields().size(), "no rating field without a rating");
        assertNull(embed.getThumbnail());
        assertNull(embed.getFooter());
        assertEquals(0x5865F2, embed.getColorRaw());
    }

    @Test void theModulePostsToAPublicReviewsChannelWithoutMentionsAndMarksAfterConfirmation() throws Exception {
        var plugin = mock(ShotzokCorePlugin.class);
        var module = new ShotzokDiscordModule(plugin);
        var yaml = StrictYamlConfigLoader.load(Path.of("src/main/resources/discord.yml")).yaml();
        yaml.set("enabled", true); yaml.set("guild-id", "123456789012345670"); yaml.set("channels.reviews", "123456789012345671");
        module.config = DiscordConfig.read(yaml); module.renderer = new DiscordRenderer(module.config);
        assertTrue(module.ownsDelivery("reviews"));
        module.jda = mock(JDA.class); module.available = true;
        when(module.jda.getStatus()).thenReturn(JDA.Status.CONNECTED);
        TextChannel channel = mock(TextChannel.class); Guild guild = mock(Guild.class); Role everyone = mock(Role.class);
        SelfMember self = mock(SelfMember.class); Message message = mock(Message.class);
        MessageCreateAction send = mock(MessageCreateAction.class, RETURNS_SELF);
        when(module.jda.getTextChannelById("123456789012345671")).thenReturn(channel);
        when(channel.getId()).thenReturn("123456789012345671"); when(channel.getGuild()).thenReturn(guild);
        when(guild.getId()).thenReturn("123456789012345670"); when(guild.getPublicRole()).thenReturn(everyone); when(guild.getSelfMember()).thenReturn(self);
        when(everyone.hasPermission(channel, Permission.VIEW_CHANNEL)).thenReturn(true);
        when(self.hasPermission(channel, Permission.VIEW_CHANNEL, Permission.MESSAGE_SEND, Permission.MESSAGE_EMBED_LINKS)).thenReturn(true);
        when(message.getId()).thenReturn("123456789012345672");
        when(channel.sendMessageEmbeds(any(MessageEmbed.class))).thenReturn(send);
        when(send.submit()).thenReturn(CompletableFuture.failedFuture(new RuntimeException("offline")));
        module.store.open(directory).get();

        var book = mock(ShotzokUpdateBookPlugin.class);
        when(plugin.discordUpdateBook()).thenReturn(book);
        when(book.reviewDiscordTexts()).thenReturn(UpdateReviewSettings.DiscordTexts.DEFAULTS);
        when(book.undeliveredReviews(DiscordReviewDelivery.MAX_PER_SYNC)).thenReturn(List.of(review("UR-20260927-AAAAAA", 5, "@everyone nice")));
        when(book.markReviewDelivered(any(), any())).thenReturn(true);
        try {
            assertThrows(ExecutionException.class, () -> module.publishReviews().get());
            verify(book, never()).markReviewDelivered(any(), any());

            when(send.submit()).thenReturn(CompletableFuture.completedFuture(message));
            assertEquals(1, module.publishReviews().get());
            verify(book).markReviewDelivered("UR-20260927-AAAAAA", "123456789012345672");
            verify(send, atLeastOnce()).setAllowedMentions(List.of());

            // A marker that failed to save is retried without posting the review twice.
            assertEquals(1, module.publishReviews().get());
            verify(send, times(2)).submit();
        } finally { module.onDisable(); }
    }

    private static UpdateReview review(String id, int rating, String text) {
        return new UpdateReview(id, UUID.randomUUID(), "Steve", "2026-09-27", rating, text, Instant.now(), false, "");
    }
}
