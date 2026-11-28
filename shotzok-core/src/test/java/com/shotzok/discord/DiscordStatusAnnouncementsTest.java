package com.shotzok.discord;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.entities.MessageEmbed;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DiscordStatusAnnouncementsTest {
    @Test void retriesFailedEventsInOrderAndIgnoresUnchangedStates() {
        List<String> sent = new ArrayList<>();
        var attempts = new AtomicInteger();
        var queue = new DiscordStatusAnnouncements(embed -> {
            sent.add(embed.getTitle());
            return attempts.getAndIncrement() == 0 ? CompletableFuture.failedFuture(new IllegalStateException("offline"))
                    : CompletableFuture.completedFuture(null);
        }, () -> fail("No overflow expected"));
        assertFalse(queue.observe("starting", embed("starting")));
        assertTrue(queue.observe("playable", embed("online")));
        assertFalse(queue.observe("playable", embed("different player count")));
        assertThrows(CompletionException.class, () -> queue.flush().join());
        queue.observe("maintenance", embed("maintenance"));
        queue.observe("playable", embed("online again"));
        queue.flush().join();
        queue.flush().join();
        assertEquals(List.of("online", "online", "maintenance", "online again"), sent);
    }

    @Test void shutdownPrioritizesFinalStateAndDoesNotDuplicateRestart() {
        List<String> sent = new ArrayList<>();
        var first = new CompletableFuture<Void>();
        var queue = new DiscordStatusAnnouncements(embed -> {
            sent.add(embed.getTitle());
            return sent.size() == 1 ? first : CompletableFuture.completedFuture(null);
        }, () -> fail("No overflow expected"));
        queue.observe("playable", embed("online"));
        CompletableFuture<Void> sending = queue.flush();
        assertSame(sending, queue.flush());
        queue.observe("maintenance", embed("stale maintenance"));
        var finished = queue.finish("restarting", embed("restarting"));
        assertFalse(finished.isDone());
        first.complete(null);
        finished.join();
        queue.finish("restarting", embed("duplicate restart")).join();
        assertEquals(List.of("online", "restarting"), sent);
    }

    @Test void outageBacklogIsBoundedAndRetainsTheNewestState() {
        List<String> sent = new ArrayList<>();
        var warnings = new AtomicInteger();
        var queue = new DiscordStatusAnnouncements(embed -> {
            sent.add(embed.getTitle()); return CompletableFuture.completedFuture(null);
        }, warnings::incrementAndGet);
        for (int i = 0; i < 50; i++) queue.observe(i % 2 == 0 ? "playable" : "maintenance", embed("event " + i));
        queue.flush().join();
        assertEquals(32, sent.size());
        assertEquals("event 0", sent.getFirst());
        assertEquals("event 49", sent.getLast());
        assertEquals(18, warnings.get());
    }

    private static MessageEmbed embed(String title) { return new EmbedBuilder().setTitle(title).build(); }
}
