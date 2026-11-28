package com.shotzok.discord;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import net.dv8tion.jda.api.entities.MessageEmbed;

/** Ordered, bounded status events; failed sends remain pending for the next sync. */
final class DiscordStatusAnnouncements {
    private final Function<MessageEmbed, CompletableFuture<Void>> sender;
    private final Runnable overflowWarning;
    private final Deque<Notice> pending = new ArrayDeque<>();
    private String observed, delivered;
    private CompletableFuture<Void> draining;

    DiscordStatusAnnouncements(Function<MessageEmbed, CompletableFuture<Void>> sender, Runnable overflowWarning) {
        this.sender = sender;
        this.overflowWarning = overflowWarning;
    }

    synchronized boolean observe(String state, MessageEmbed embed) {
        if (state.equals("starting") || state.equals(observed)) return false;
        observed = state;
        if (pending.size() >= 32) {
            // Keep the in-flight head and the newest state, even during a prolonged outage.
            pending.removeLast();
            overflowWarning.run();
        }
        pending.addLast(new Notice(state, embed));
        return true;
    }

    synchronized CompletableFuture<Void> flush() {
        if (draining != null) return draining;
        if (pending.isEmpty()) return CompletableFuture.completedFuture(null);
        CompletableFuture<Void> result = new CompletableFuture<>();
        draining = result;
        sendNext();
        return result;
    }

    synchronized CompletableFuture<Void> finish(String state, MessageEmbed embed) {
        // Shutdown has a short deadline. Skip stale unsent announcements before the final state.
        Notice active = draining == null ? null : pending.peekFirst();
        pending.clear();
        if (active != null) pending.addLast(active);
        observed = state;
        if (active != null ? !active.state.equals(state) : !state.equals(delivered))
            pending.addLast(new Notice(state, embed));
        return flush();
    }

    private void sendNext() {
        Notice notice = pending.peekFirst();
        if (notice == null) {
            CompletableFuture<Void> done = draining;
            draining = null;
            done.complete(null);
            return;
        }
        CompletableFuture<Void> sent;
        try { sent = sender.apply(notice.embed); }
        catch (RuntimeException failure) { sent = CompletableFuture.failedFuture(failure); }
        sent.whenComplete((ignored, failure) -> {
            synchronized (this) {
                if (failure != null) {
                    CompletableFuture<Void> failed = draining;
                    draining = null;
                    failed.completeExceptionally(failure);
                } else {
                    pending.removeFirst();
                    delivered = notice.state;
                    sendNext();
                }
            }
        });
    }

    private record Notice(String state, MessageEmbed embed) {}
}
