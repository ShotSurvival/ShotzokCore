package com.shotzok.modpanel;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import litebans.api.Entry;
import litebans.api.Events;
import litebans.api.Database;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

/** Loaded only when the optional LiteBans plugin is enabled. API events are asynchronous. */
final class LiteBansBridge implements AutoCloseable {
    private record Key(UUID target, String type) { }
    private record Pending(UUID staff, String player, ModerationChoice choice, long started,
                           BukkitTask timeout) { }
    private record Result(UUID target, UUID staff, String type, String template, String reason,
                          String duration, long id, long started, boolean active) { }
    private final ShotzokModPanelPlugin module;
    private final Map<Key, Pending> pending = new HashMap<>();
    private record Removal(UUID staff, String player, BukkitTask timeout) { }
    private final Map<UUID, Removal> removals = new HashMap<>();
    private final Semaphore queries = new Semaphore(4);
    private final Events events;
    private final Events.Listener listener;
    private volatile boolean closed;

    LiteBansBridge(ShotzokModPanelPlugin module) {
        this.module = module;
        events = Events.get();
        listener = new Events.Listener() {
            @Override public void entryRemoved(Entry entry) {
                if (closed || !"mute".equals(entry.getType())) return;
                try {
                    UUID target = uuid(entry.getUuid()), staff = uuid(entry.getRemovedByUUID());
                    Bukkit.getScheduler().runTask(module.bukkitPlugin(), () -> {
                        if (closed) return;
                        Removal request = removals.get(target);
                        if (request == null || !request.staff().equals(staff)) return;
                        removals.remove(target);
                        request.timeout().cancel();
                        Player moderator = Bukkit.getPlayer(staff);
                        if (moderator != null && moderator.isOnline())
                            module.message(moderator, "unmuted", Map.of("player", request.player()));
                    });
                } catch (IllegalArgumentException | NullPointerException ignored) { }
            }
            @Override public void entryAdded(Entry entry) {
                if (closed) return;
                Result result;
                try {
                    result = new Result(uuid(entry.getUuid()), uuid(entry.getExecutorUUID()),
                            entry.getType(), entry.getTemplateName(), entry.getReason(),
                            entry.getDurationString(), entry.getId(), entry.getDateStart(), entry.isActive());
                } catch (IllegalArgumentException | NullPointerException ignored) { return; }
                Bukkit.getScheduler().runTask(module.bukkitPlugin(), () -> complete(result));
            }
        };
        events.register(listener);
    }

    void unmute(Player moderator, UUID target, String name) {
        if (removals.containsKey(target) || pending.containsKey(new Key(target, "mute"))) {
            module.message(moderator, "punishment-pending", Map.of("player", name)); return;
        }
        BukkitTask timeout = Bukkit.getScheduler().runTaskLater(module.bukkitPlugin(), () -> {
            Removal request = removals.remove(target);
            if (request != null) {
                Player staff = Bukkit.getPlayer(request.staff());
                if (staff != null && staff.isOnline()) module.message(staff, "unmute-unconfirmed", Map.of("player", name));
            }
        }, 400L);
        removals.put(target, new Removal(moderator.getUniqueId(), name, timeout));
        try {
            // Native command keeps own-only restrictions, immunity and attribution intact.
            if (Bukkit.dispatchCommand(moderator, "litebans:unmute " + target)) return;
        } catch (RuntimeException e) {
            module.bukkitPlugin().getLogger().warning("[HelperPanel] LiteBans rejected unmute: " + e.getClass().getSimpleName());
        }
        removals.remove(target); timeout.cancel();
        module.message(moderator, "punishment-failed", Map.of("player", name));
    }

    /** Bounded database work off-thread, with a UI timeout and no automatic retry. */
    void loadMuteStatus(UUID target, Consumer<MuteStatus> callback) {
        if (closed) return;
        if (!queries.tryAcquire()) {
            Bukkit.getScheduler().runTask(module.bukkitPlugin(), () -> {
                if (!closed) callback.accept(MuteStatus.of(MuteStatus.State.UNAVAILABLE));
            });
            return;
        }
        AtomicBoolean delivered = new AtomicBoolean();
        BukkitTask timeout = Bukkit.getScheduler().runTaskLater(module.bukkitPlugin(), () -> {
            if (!closed && delivered.compareAndSet(false, true)) callback.accept(MuteStatus.of(MuteStatus.State.UNAVAILABLE));
        }, 200L);
        Bukkit.getScheduler().runTaskAsynchronously(module.bukkitPlugin(), () -> {
            MuteStatus result;
            try { result = readMute(target); }
            catch (RuntimeException | LinkageError e) { result = MuteStatus.of(MuteStatus.State.UNAVAILABLE); }
            finally { queries.release(); }
            MuteStatus snapshot = result;
            if (closed) return;
            try {
                Bukkit.getScheduler().runTask(module.bukkitPlugin(), () -> {
                    timeout.cancel();
                    if (!closed && delivered.compareAndSet(false, true)) callback.accept(snapshot);
                });
            } catch (org.bukkit.plugin.IllegalPluginAccessException ignored) { /* Plugin stopped during lookup. */ }
        });
    }

    static MuteStatus readMute(UUID target) {
        Entry entry = Database.get().getMute(target, null, Database.ANY_SERVER_SCOPE);
        long now = System.currentTimeMillis();
        if (entry == null || !entry.isActive() || entry.isExpired(now)) return MuteStatus.of(MuteStatus.State.CLEAR);
        return new MuteStatus(MuteStatus.State.ACTIVE, text(entry.getReason()), text(entry.getExecutorName()),
                text(entry.getRemainingDurationString(now)), text(entry.getServerScope()));
    }

    private static String text(String value) { return value == null || value.isBlank() ? "-" : value; }

    boolean submit(Player moderator, UUID target, String player, ModerationChoice choice) {
        Key key = new Key(target, choice.type().name().toLowerCase(Locale.ROOT));
        if (pending.containsKey(key) || key.type().equals("mute") && removals.containsKey(target)) {
            module.message(moderator, "punishment-pending", Map.of("player", player));
            return false;
        }
        BukkitTask timeout = Bukkit.getScheduler().runTaskLater(module.bukkitPlugin(), () -> {
            Pending expired = pending.remove(key);
            if (expired != null) {
                feedback(expired, "punishment-unconfirmed", Map.of("player", player));
                module.bukkitPlugin().getLogger().warning("[ModPanel] No LiteBans confirmation for "
                        + key.type() + " on " + player + "; no automatic retry.");
            }
        }, 20 * 20L);
        Pending request = new Pending(moderator.getUniqueId(), player, choice, System.currentTimeMillis(), timeout);
        pending.put(key, request);
        // Dispatch as the actual staff member: LiteBans retains its permissions, immunity,
        // limits, ladder progression and attribution. Do not emulate these as console.
        String argument = choice.custom() ? "duration:permanent -- " + choice.reason() : choice.template();
        try {
            if (Bukkit.dispatchCommand(moderator, "litebans:" + key.type() + " " + target + " " + argument))
                return true;
        } catch (RuntimeException e) {
            module.bukkitPlugin().getLogger().warning("[ModPanel] LiteBans rejected command: " + e.getClass().getSimpleName());
        }
        pending.remove(key);
        timeout.cancel();
        module.message(moderator, "punishment-failed", Map.of("player", player));
        return false;
    }

    private void complete(Result result) {
        if (closed) return;
        Key key = new Key(result.target(), result.type());
        Pending request = pending.get(key);
        if (request == null || !result.active() || !request.staff().equals(result.staff())
                || result.started() < request.started() - 1_000) return;
        ModerationChoice choice = request.choice();
        if (choice.custom() ? !choice.reason().equals(result.reason()) : !choice.template().equals(result.template())) return;
        pending.remove(key);
        request.timeout().cancel();
        feedback(request, "punished", Map.of("player", request.player(), "type", result.type(),
                "reason", result.reason(), "duration", result.duration(), "id", Long.toString(result.id())));
        module.bukkitPlugin().getLogger().info("[ModPanel] LiteBans confirmed " + result.type()
                + " #" + result.id() + " on " + request.player() + " by " + result.staff());
    }

    private void feedback(Pending request, String key, Map<String, String> values) {
        Player moderator = Bukkit.getPlayer(request.staff());
        if (moderator != null && moderator.isOnline()) module.message(moderator, key, values);
    }

    static UUID uuid(String text) {
        if (text.length() == 32) text = text.replaceFirst(
                "([0-9a-fA-F]{8})([0-9a-fA-F]{4})([0-9a-fA-F]{4})([0-9a-fA-F]{4})([0-9a-fA-F]{12})", "$1-$2-$3-$4-$5");
        return UUID.fromString(text);
    }

    @Override public void close() {
        closed = true;
        events.unregister(listener);
        pending.values().forEach(p -> p.timeout().cancel());
        pending.clear();
        removals.values().forEach(p -> p.timeout().cancel());
        removals.clear();
    }
}
