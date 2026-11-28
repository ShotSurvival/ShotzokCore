package com.shotzok.settings;

import com.shotzok.core.AtomicConfigWriter;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

/**
 * Player settings and ignore lists, backed by {@code data.yml}.
 *
 * <p>Threading: Bukkit's {@link YamlConfiguration} is not thread-safe, and
 * {@link #get(UUID)} and {@link #isIgnoring(UUID, UUID)} are reached from the
 * async chat thread. Two rules keep that safe:
 * <ul>
 *   <li>Ignore lists are indexed in full into a concurrent map whenever
 *       {@code data.yml} is (re)loaded, so an ignore lookup never reads the
 *       YAML at all. An owner absent from the index has no ignores.</li>
 *   <li>Every read and write of {@code data} happens under {@code dataLock},
 *       so a settings lookup that misses the cache off the main thread reads
 *       a consistent tree. No cache map is ever touched while holding that
 *       lock, because a cache miss takes the lock from inside
 *       {@code computeIfAbsent}.</li>
 * </ul>
 */
public final class SettingsService {
    /** How long {@code /settings reload} waits for queued writes before re-reading. */
    static final long RELOAD_FLUSH_TIMEOUT_SECONDS = 5L;

    private final ShotzokSettingsPlugin plugin;
    private final Map<UUID, PlayerSettings> cache = new ConcurrentHashMap<>();
    private final Map<UUID, PlayerSettings> persisted = new ConcurrentHashMap<>();
    private final Map<UUID, AtomicLong> revisions = new ConcurrentHashMap<>();
    private final Map<UUID, Set<UUID>> ignoredCache = new ConcurrentHashMap<>();
    private final Map<UUID, Set<UUID>> persistedIgnored = new ConcurrentHashMap<>();
    private final Map<UUID, AtomicLong> ignoreRevisions = new ConcurrentHashMap<>();
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "shotzok-settings-io");
        thread.setDaemon(true);
        return thread;
    });
    private final Object dataLock = new Object();
    private volatile File file;
    private volatile YamlConfiguration data;

    public SettingsService(ShotzokSettingsPlugin plugin) {
        this.plugin = plugin;
    }

    /**
     * (Re)reads {@code data.yml}. On a reload, writes already queued on the
     * settings I/O thread are flushed first; re-reading while one was still in
     * flight used to load the older file and drop the newer in-memory change.
     * If the queue does not drain in time the in-memory state, which is the
     * newer one, is kept and the file is not re-read.
     */
    public void load() {
        if (data != null && !flushPendingWrites()) {
            plugin.getLogger().warning("Player settings writes did not flush within "
                    + RELOAD_FLUSH_TIMEOUT_SECONDS + " seconds; keeping the in-memory "
                    + "settings instead of re-reading data.yml.");
            return;
        }
        File target = new File(plugin.getDataFolder(), "data.yml");
        YamlConfiguration loaded = YamlConfiguration.loadConfiguration(target);
        Map<UUID, Set<UUID>> ignores = indexIgnoredPlayers(loaded);
        synchronized (dataLock) {
            this.file = target;
            this.data = loaded;
        }
        cache.clear();
        persisted.clear();
        revisions.clear();
        // Replace rather than clear-then-fill, so a concurrent chat lookup
        // never sees an owner's list briefly missing.
        ignoredCache.keySet().retainAll(ignores.keySet());
        ignoredCache.putAll(ignores);
        persistedIgnored.keySet().retainAll(ignores.keySet());
        persistedIgnored.putAll(ignores);
        ignoreRevisions.clear();
    }

    /** Waits until every write queued before this call has completed. */
    boolean flushPendingWrites() {
        try {
            ioExecutor.submit(() -> { }).get(RELOAD_FLUSH_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            return true;
        } catch (RejectedExecutionException exception) {
            // Shut down: nothing further can be queued, and shutdown() already waited.
            return true;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return false;
        } catch (ExecutionException | TimeoutException exception) {
            return false;
        }
    }

    public PlayerSettings get(Player player) {
        return get(player.getUniqueId());
    }

    public PlayerSettings get(UUID uuid) {
        return cache.computeIfAbsent(uuid, key -> {
            PlayerSettings loaded = loadSettings(key);
            persisted.putIfAbsent(key, loaded);
            return loaded;
        });
    }

    public CompletableFuture<Boolean> set(UUID uuid, PlayerSettings settings) {
        PlayerSettings previous = get(uuid);
        long revision = nextRevision(uuid);
        cache.put(uuid, settings);
        writeSettings(uuid, settings);
        return save().thenApply(saved -> {
            if (saved) {
                persisted.put(uuid, settings);
            } else if (currentRevision(uuid) == revision) {
                PlayerSettings durable = persisted.getOrDefault(uuid, previous);
                cache.compute(uuid, (ignored, value) ->
                        value != null && value.equals(settings) ? durable : value);
            }
            return saved;
        });
    }

    public void reset(UUID uuid) {
        nextRevision(uuid);
        nextIgnoreRevision(uuid);
        // Clear the file tree first: a concurrent cache miss between the two
        // steps then reads the reset (default) values, never the old ones.
        synchronized (dataLock) {
            data.set(uuid.toString(), null);
        }
        cache.remove(uuid);
        persisted.remove(uuid);
        ignoredCache.remove(uuid);
        persistedIgnored.remove(uuid);
        save();
    }

    /**
     * The owner's ignore list. Served only from the in-memory index built at
     * load, never from the YAML, so it is safe on the async chat thread.
     */
    public Set<UUID> ignoredPlayers(UUID owner) {
        if (owner == null) {
            return Set.of();
        }
        return ignoredCache.getOrDefault(owner, Set.of());
    }

    public boolean isIgnoring(UUID owner, UUID actor) {
        return owner != null && actor != null && ignoredPlayers(owner).contains(actor);
    }

    public CompletableFuture<Boolean> setIgnoring(
            UUID owner,
            UUID target,
            boolean ignoring
    ) {
        if (owner == null || target == null || owner.equals(target)) {
            return CompletableFuture.completedFuture(false);
        }
        Set<UUID> current = ignoredPlayers(owner);
        if (current.contains(target) == ignoring) {
            return CompletableFuture.completedFuture(true);
        }
        Set<UUID> updated = new LinkedHashSet<>(current);
        if (ignoring) {
            updated.add(target);
        } else {
            updated.remove(target);
        }
        Set<UUID> immutable = Set.copyOf(updated);
        long revision = nextIgnoreRevision(owner);
        ignoredCache.put(owner, immutable);
        writeIgnoredPlayers(owner, immutable);
        return save().thenApply(saved -> {
            if (saved) {
                persistedIgnored.put(owner, immutable);
            } else if (currentIgnoreRevision(owner) == revision) {
                Set<UUID> durable = persistedIgnored.getOrDefault(owner, current);
                ignoredCache.put(owner, durable);
            }
            return saved;
        });
    }

    /** RAM-only lookup for PlaceholderAPI and other arbitrary-thread readers. */
    public Optional<PlayerSettings> cached(UUID uuid) {
        return Optional.ofNullable(cache.get(uuid));
    }

    public boolean receivePayments(UUID uuid) {
        return get(uuid).receivePayments();
    }

    public boolean auctionPurchaseConfirmation(UUID uuid) {
        return get(uuid).auctionPurchaseConfirmation();
    }

    public boolean auctionSounds(UUID uuid) {
        return get(uuid).auctionSounds();
    }

    public boolean auctionSoldNotifications(UUID uuid) {
        return get(uuid).auctionSoldNotifications();
    }

    public boolean paymentChatMessages(UUID uuid) {
        return get(uuid).paymentChatMessages();
    }

    /**
     * Updates the Phase 4 payment preference and completes only after the
     * atomic settings-file replacement has succeeded or failed.
     */
    public CompletableFuture<Boolean> setReceivePayments(UUID uuid, boolean accepting) {
        PlayerSettings current = get(uuid);
        if (current.receivePayments() == accepting) {
            return CompletableFuture.completedFuture(true);
        }
        long revision = nextRevision(uuid);
        PlayerSettings updated = SettingsKeys.withValue(
                current, SettingsKeys.RECEIVE_PAYMENTS, accepting);
        cache.put(uuid, updated);
        writeSettings(uuid, updated);
        return save().thenApply(saved -> {
            if (saved) {
                persisted.put(uuid, updated);
            } else if (currentRevision(uuid) == revision) {
                PlayerSettings durable = persisted.getOrDefault(uuid, current);
                cache.compute(uuid, (ignored, value) ->
                        value != null && value.equals(updated) ? durable : value);
            }
            return saved;
        });
    }

    public void shutdown() {
        ioExecutor.shutdown();
        try {
            if (!ioExecutor.awaitTermination(5, TimeUnit.SECONDS)) {
                plugin.getLogger().warning("Player settings writes did not flush within five seconds.");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    public boolean advancementFeedbackEnabled(UUID uuid) {
        return get(uuid).advancementXpFeedback();
    }

    public boolean challengeAutoClaimEnabled(UUID uuid) {
        return get(uuid).challengeAutoClaim();
    }

    public boolean passiveKeyNotificationsEnabled(UUID uuid) {
        return get(uuid).passiveKeyNotifications();
    }

    public boolean outgoingTpaConfirmationEnabled(UUID uuid) {
        return get(uuid).outgoingTpaConfirmation();
    }

    public boolean tpaAutoAcceptEnabled(UUID uuid) {
        return get(uuid).tpaAutoAccept();
    }

    public boolean tpaChatMessagesEnabled(UUID uuid) {
        return get(uuid).tpaChatMessages();
    }

    public boolean incomingTpaConfirmationEnabled(UUID uuid) {
        return get(uuid).incomingTpaConfirmation();
    }

    public boolean receiveTpaRequests(UUID uuid) {
        return get(uuid).receiveTpaRequests();
    }

    public boolean receiveTpaHereRequests(UUID uuid) {
        return get(uuid).receiveTpaHereRequests();
    }

    private PlayerSettings loadSettings(UUID uuid) {
        synchronized (dataLock) {
            return readSettings(uuid);
        }
    }

    private PlayerSettings readSettings(UUID uuid) {
        String path = uuid.toString();
        return new PlayerSettings(
                data.getBoolean(path + ".public-chat", plugin.getConfig().getBoolean("defaults.public-chat", true)),
                data.getBoolean(path + ".private-messages", plugin.getConfig().getBoolean("defaults.private-messages", true)),
                data.getBoolean(path + ".advancement-messages", plugin.getConfig().getBoolean("defaults.advancement-messages", true)),
                data.getBoolean(path + ".scoreboard", plugin.getConfig().getBoolean("defaults.scoreboard", true)),
                data.getBoolean(path + ".scoreboard-keys", plugin.getConfig().getBoolean("defaults.scoreboard-keys", true)),
                data.getBoolean(path + ".scoreboard-rebirth", plugin.getConfig().getBoolean("defaults.scoreboard-rebirth", true)),
                data.getBoolean(path + ".scoreboard-level", plugin.getConfig().getBoolean("defaults.scoreboard-level", true)),
                data.getBoolean(path + ".scoreboard-playtime", plugin.getConfig().getBoolean("defaults.scoreboard-playtime", true)),
                data.getBoolean(path + ".scoreboard-ping", plugin.getConfig().getBoolean("defaults.scoreboard-ping", true)),
                data.getBoolean(path + ".advancementxp-feedback", plugin.getConfig().getBoolean("defaults.advancementxp-feedback", true)),
                data.getBoolean(path + ".passive-key-notifications", plugin.getConfig().getBoolean("defaults.passive-key-notifications", true)),
                data.getBoolean(path + ".night-vision", plugin.getConfig().getBoolean("defaults.night-vision", false)),
                data.getBoolean(path + ".death-messages", plugin.getConfig().getBoolean("defaults.death-messages", true)),
                data.getBoolean(path + ".mob-spawning", plugin.getConfig().getBoolean("defaults.mob-spawning", true)),
                data.getBoolean(path + ".mob-targeting", plugin.getConfig().getBoolean("defaults.mob-targeting", true)),
                data.getBoolean(path + ".phantom-targeting", plugin.getConfig().getBoolean("defaults.phantom-targeting", true)),
                data.getBoolean(path + ".challenge-auto-claim", plugin.getConfig().getBoolean("defaults.challenge-auto-claim", false)),
                data.getBoolean(path + ".tpa-auto-accept", plugin.getConfig().getBoolean("defaults.tpa-auto-accept", false)),
                data.getBoolean(path + ".tpa-chat-messages", plugin.getConfig().getBoolean("defaults.tpa-chat-messages", true)),
                data.getBoolean(path + ".outgoing-tpa-confirmation", plugin.getConfig().getBoolean("defaults.outgoing-tpa-confirmation", true)),
                data.getBoolean(path + ".incoming-tpa-confirmation", plugin.getConfig().getBoolean("defaults.incoming-tpa-confirmation", true)),
                data.getBoolean(path + ".receive-tpa-requests", plugin.getConfig().getBoolean("defaults.receive-tpa-requests", true)),
                data.getBoolean(path + ".receive-tpahere-requests", plugin.getConfig().getBoolean("defaults.receive-tpahere-requests", true)),
                data.getBoolean(path + ".scoreboard-money", plugin.getConfig().getBoolean("defaults.scoreboard-money", true)),
                data.getBoolean(path + ".receive-payments", plugin.getConfig().getBoolean("defaults.receive-payments", true)),
                data.getBoolean(
                        path + ".auction-purchase-confirmation",
                        plugin.getConfig().getBoolean(
                                "defaults.auction-purchase-confirmation", true)),
                data.getBoolean(
                        path + ".auction-sounds",
                        plugin.getConfig().getBoolean("defaults.auction-sounds", true)),
                data.getBoolean(
                        path + ".auction-sold-notifications",
                        plugin.getConfig().getBoolean(
                                "defaults.auction-sold-notifications", true)),
                data.getBoolean(
                        path + ".scoreboard-kills",
                        plugin.getConfig().getBoolean(
                                "defaults.scoreboard-kills", true)),
                data.getBoolean(
                        path + ".scoreboard-deaths",
                        plugin.getConfig().getBoolean(
                                "defaults.scoreboard-deaths", true)),
                data.getBoolean(
                        path + ".payment-chat-messages",
                        plugin.getConfig().getBoolean(
                                "defaults.payment-chat-messages", true)),
                data.getBoolean(path + ".sell-cash-payout",
                        plugin.getConfig().getBoolean("defaults.sell-cash-payout", true))
        );
    }

    /** Every owner's ignore list in {@code source}; owners without one are omitted. */
    private Map<UUID, Set<UUID>> indexIgnoredPlayers(YamlConfiguration source) {
        Map<UUID, Set<UUID>> index = new HashMap<>();
        for (String key : source.getKeys(false)) {
            final UUID owner;
            try {
                owner = UUID.fromString(key);
            } catch (IllegalArgumentException notAPlayer) {
                continue;
            }
            Set<UUID> ignored = readIgnoredPlayers(source, owner);
            if (!ignored.isEmpty()) {
                index.put(owner, ignored);
            }
        }
        return index;
    }

    private Set<UUID> readIgnoredPlayers(YamlConfiguration source, UUID owner) {
        Set<UUID> ignored = new LinkedHashSet<>();
        for (String raw : source.getStringList(owner + ".ignored-players")) {
            try {
                UUID target = UUID.fromString(raw);
                if (!owner.equals(target)) {
                    ignored.add(target);
                }
            } catch (IllegalArgumentException ignoredValue) {
                plugin.getLogger().warning(
                        "Ignored malformed ignored-player UUID for " + owner + ".");
            }
        }
        return Set.copyOf(ignored);
    }

    private void writeIgnoredPlayers(UUID owner, Set<UUID> ignored) {
        List<String> values = ignored.stream()
                .map(UUID::toString)
                .sorted()
                .toList();
        synchronized (dataLock) {
            data.set(owner + ".ignored-players", values);
        }
    }

    private void writeSettings(UUID uuid, PlayerSettings settings) {
        synchronized (dataLock) {
            writeSettingsLocked(uuid, settings);
        }
    }

    private void writeSettingsLocked(UUID uuid, PlayerSettings settings) {
        String path = uuid.toString();
        data.set(path + ".sell-cash-payout", settings.sellCashPayout());
        data.set(path + ".public-chat", settings.publicChat());
        data.set(path + ".private-messages", settings.privateMessages());
        data.set(path + ".advancement-messages", settings.advancementMessages());
        data.set(path + ".scoreboard", settings.scoreboard());
        data.set(path + ".scoreboard-keys", settings.scoreboardKeys());
        data.set(path + ".scoreboard-rebirth", settings.scoreboardRebirth());
        data.set(path + ".scoreboard-level", settings.scoreboardLevel());
        data.set(path + ".scoreboard-playtime", settings.scoreboardPlaytime());
        data.set(path + ".scoreboard-ping", settings.scoreboardPing());
        data.set(path + ".scoreboard-kills", settings.scoreboardKills());
        data.set(path + ".scoreboard-deaths", settings.scoreboardDeaths());
        data.set(path + ".advancementxp-feedback", settings.advancementXpFeedback());
        data.set(path + ".passive-key-notifications", settings.passiveKeyNotifications());
        data.set(path + ".night-vision", settings.nightVision());
        // Retired setting: remove the legacy value whenever this player's
        // settings are next persisted instead of carrying dead data forever.
        data.set(path + ".join-leave-messages", null);
        data.set(path + ".death-messages", settings.deathMessages());
        data.set(path + ".mob-spawning", settings.mobSpawning());
        data.set(path + ".mob-targeting", settings.mobTargeting());
        data.set(path + ".phantom-targeting", settings.phantomTargeting());
        data.set(path + ".challenge-auto-claim", settings.challengeAutoClaim());
        data.set(path + ".tpa-auto-accept", settings.tpaAutoAccept());
        data.set(path + ".tpa-chat-messages", settings.tpaChatMessages());
        data.set(path + ".outgoing-tpa-confirmation", settings.outgoingTpaConfirmation());
        data.set(path + ".incoming-tpa-confirmation", settings.incomingTpaConfirmation());
        data.set(path + ".receive-tpa-requests", settings.receiveTpaRequests());
        data.set(path + ".receive-tpahere-requests", settings.receiveTpaHereRequests());
        data.set(path + ".scoreboard-money", settings.scoreboardMoney());
        data.set(path + ".receive-payments", settings.receivePayments());
        data.set(path + ".auction-purchase-confirmation", settings.auctionPurchaseConfirmation());
        data.set(path + ".auction-sounds", settings.auctionSounds());
        data.set(path + ".auction-sold-notifications", settings.auctionSoldNotifications());
        data.set(path + ".payment-chat-messages", settings.paymentChatMessages());
    }

    private CompletableFuture<Boolean> save() {
        // Reconcile any earlier failed ignore write before taking the next
        // main-thread snapshot. Completion handlers never mutate Bukkit YAML
        // from the settings I/O thread.
        ignoredCache.forEach(this::writeIgnoredPlayers);
        String contents;
        synchronized (dataLock) {
            contents = data.saveToString();
        }
        CompletableFuture<Boolean> result = new CompletableFuture<>();
        try {
            ioExecutor.execute(() -> result.complete(writeAtomic(contents)));
        } catch (RejectedExecutionException exception) {
            plugin.getLogger().warning("Player settings write was rejected during shutdown.");
            result.complete(false);
        }
        return result;
    }

    private long nextRevision(UUID uuid) {
        return revisions.computeIfAbsent(uuid, ignored -> new AtomicLong())
                .incrementAndGet();
    }

    private long currentRevision(UUID uuid) {
        AtomicLong revision = revisions.get(uuid);
        return revision == null ? 0L : revision.get();
    }

    private long nextIgnoreRevision(UUID uuid) {
        return ignoreRevisions.computeIfAbsent(uuid, ignored -> new AtomicLong())
                .incrementAndGet();
    }

    private long currentIgnoreRevision(UUID uuid) {
        AtomicLong revision = ignoreRevisions.get(uuid);
        return revision == null ? 0L : revision.get();
    }

    private boolean writeAtomic(String contents) {
        try {
            Files.createDirectories(file.getParentFile().toPath());
            AtomicConfigWriter.writeUtf8(file.toPath(), contents);
            return true;
        } catch (IOException exception) {
            plugin.getLogger().severe("Could not save player settings: " + exception.getMessage());
            return false;
        }
    }
}
