package com.shotzok.discord;

import com.shotzok.economy.auction.AuctionPublicPage;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/** Opt-in DMs backed by durable preferences and public, validated game projections. */
final class DiscordAlerts {
    private final ShotzokDiscordModule bot;
    private final AtomicBoolean running = new AtomicBoolean();
    private long lastWatchId;
    private String eventKey;

    DiscordAlerts(ShotzokDiscordModule bot) { this.bot = bot; }

    void observeEvent() {
        if (!bot.usable() || !bot.config.feature("event-alerts")) return;
        Map<String, String> event = bot.plugin.discordEvent(); // Called from the Minecraft main thread.
        String phase = event.getOrDefault("phase", "IDLE");
        String key = event.getOrDefault("event", "") + "\u0000" + phase;
        String previous = eventKey;
        eventKey = key;
        if (previous == null || previous.equals(key) || !Set.of("JOINING", "READY", "LIVE").contains(phase)) return;
        String phaseName = bot.config.text("labels.phases." + phase, phase);
        String message = DiscordRenderer.render(bot.config.text("messages.event-alert",
                "%event% is now %phase%. Join with /event in Minecraft."),
                Map.of("event", event.getOrDefault("event", ""), "phase", phaseName));
        bot.store.notificationSubscribers("events").thenAccept(members -> {
            for (String member : members) send(member, message).exceptionally(failure -> null);
        }).exceptionally(failure -> { bot.warn("Event alerts will retry on the next event change."); return null; });
    }

    void tick() {
        if (!bot.usable() || !running.compareAndSet(false, true)) return;
        CompletableFuture.allOf(watchCycle(), reportCycle()).whenComplete((ignored, failure) -> {
            running.set(false);
            if (failure != null && !bot.closing) bot.warn("Discord personal alerts will retry after a storage or connection failure.");
        });
    }

    private CompletableFuture<Void> watchCycle() {
        if (!bot.config.feature("auction-watchlists")) return CompletableFuture.completedFuture(null);
        return bot.store.watchBatch(lastWatchId, 4).thenCompose(watches -> {
            if (watches.isEmpty()) { lastWatchId = 0; return CompletableFuture.completedFuture(null); }
            lastWatchId = watches.getLast().id();
            CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);
            for (DiscordStore.Watch watch : watches) {
                chain = chain.thenCompose(ignored -> bot.store.notifications(watch.discord(), "watch", true)
                        .thenCompose(enabled -> enabled ? processWatch(watch) : CompletableFuture.completedFuture(null))
                        .exceptionally(failure -> null));
            }
            return chain;
        });
    }

    private CompletableFuture<Void> processWatch(DiscordStore.Watch watch) {
        List<Map<String, String>> matches = new ArrayList<>();
        return collect(watch, 0, matches).thenCompose(ignored -> {
            if (matches.isEmpty()) return CompletableFuture.completedFuture(null);
            matches.sort(Comparator.comparingLong(row -> Long.parseLong(row.get("listing"))));
            List<Map<String, String>> next = matches.subList(0, Math.min(5, matches.size()));
            List<String> lines = next.stream().map(row -> DiscordRenderer.render(bot.config.text("labels.watch-line",
                    "#%listing% • %quantity%x %item% • %price% • %seller%"), row)).toList();
            String message = bot.config.text("messages.watch-alert", "New /ah listings for %query%:\n%entries%")
                    .replace("%query%", DiscordRenderer.literal(watch.query()))
                    .replace("%entries%", String.join("\n", lines));
            if (message.isBlank()) return CompletableFuture.completedFuture(null);
            long cursor = Long.parseLong(next.getLast().get("listing"));
            return send(watch.discord(), DiscordRenderer.clip(message, 1900))
                    .thenCompose(sent -> bot.store.advanceWatch(watch.id(), watch.cursor(), cursor));
        });
    }

    private CompletableFuture<Void> collect(DiscordStore.Watch watch, int page, List<Map<String, String>> matches) {
        if (page >= 20) return CompletableFuture.failedFuture(new IllegalStateException("Watch search exceeds 300 listings"));
        return bot.main(() -> bot.plugin.discordAuctions(watch.query(), page, 15)).thenCompose(result -> result)
                .thenCompose(result -> {
                    boolean reachedOld = false;
                    for (Map<String, String> row : result.entries()) {
                        if (Long.parseLong(row.get("listing")) <= watch.cursor()) { reachedOld = true; break; }
                        matches.add(row);
                    }
                    if (reachedOld || page + 1 >= result.pages()) return CompletableFuture.completedFuture(null);
                    return collect(watch, page + 1, matches);
                });
    }

    private CompletableFuture<Void> reportCycle() {
        if (!bot.config.feature("personal-notifications")) return CompletableFuture.completedFuture(null);
        return bot.reports(null).thenCompose(cases -> {
            CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);
            for (DiscordCase entry : cases) {
                if (!Set.of("report", "bug").contains(entry.type())) continue;
                chain = chain.thenCompose(ignored -> bot.store.observeReportStatus(entry.id(), entry.status())
                        .thenCompose(changed -> changed && !entry.status().equals("OPEN") ? reportUpdate(entry) : CompletableFuture.completedFuture(null)));
            }
            return chain;
        });
    }

    private CompletableFuture<Void> reportUpdate(DiscordCase entry) {
        String reporter = entry.values().get("reporter_uuid");
        if (reporter == null) return CompletableFuture.completedFuture(null);
        return bot.store.discord(UUID.fromString(reporter)).thenCompose(discord -> {
            if (discord == null) return CompletableFuture.completedFuture(null);
            return bot.store.notifications(discord, "reports", true).thenCompose(enabled -> {
                if (!enabled) return CompletableFuture.completedFuture(null);
                String status = bot.config.text("labels.statuses." + entry.status(), entry.status());
                String message = DiscordRenderer.render(bot.config.text("messages.report-alert",
                        "Your case %id% is now %status%. Use /myreports for the latest status."),
                        Map.of("id", entry.id(), "status", status));
                return send(discord, message);
            });
        }).exceptionally(failure -> null);
    }

    CompletableFuture<Void> send(String discord, String message) {
        if (!bot.usable()) return CompletableFuture.failedFuture(new IllegalStateException("unavailable"));
        if (message == null || message.isBlank()) return CompletableFuture.completedFuture(null);
        String bounded = DiscordRenderer.clip(message, 1900);
        return bot.store.minecraft(discord).thenCompose(linked -> {
            if (linked == null) throw new IllegalStateException("link-required");
            return bot.jda.openPrivateChannelById(discord)
                    .flatMap(channel -> channel.sendMessage(bounded).setAllowedMentions(List.of()))
                    .submit().thenApply(ignored -> null);
        });
    }
}
