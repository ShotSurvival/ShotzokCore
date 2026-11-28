package com.shotzok.economy.presentation;

import com.shotzok.core.ShotzokCorePlugin;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.MoneyBalanceStatus;
import com.shotzok.economy.money.MoneyLeaderboardResult;
import com.shotzok.economy.money.MoneyPlayerBalance;
import com.shotzok.economy.money.MoneyService;
import com.shotzok.economy.money.MoneyServiceState;
import com.shotzok.economy.money.ShotzokMoneyModule;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.scheduler.BukkitTask;

/**
 * Bounded RAM-only projection for UI and PlaceholderAPI reads. All authority
 * queries still execute through MoneyService's serialized database worker.
 */
public final class MoneyPresentationService implements Listener, AutoCloseable {
    private static final int HARD_TOP_LIMIT = 200;
    private static final int HARD_PLAYER_CACHE_LIMIT = 2_000;

    private final ShotzokCorePlugin plugin;
    private final ShotzokMoneyModule moneyModule;
    private final Clock clock;
    private final long ttlMillis;
    private final int topLimit;
    private final Map<UUID, CachedBalance> balances = new ConcurrentHashMap<>();
    private final Map<UUID, String> names = new ConcurrentHashMap<>();
    private final Map<UUID, CompletableFuture<?>> balanceRefreshes = new ConcurrentHashMap<>();
    private final AtomicReference<TopSnapshot> top =
            new AtomicReference<>(TopSnapshot.unavailable());
    private final AtomicBoolean topRefresh = new AtomicBoolean();
    private final AtomicBoolean topRefreshFollowUp = new AtomicBoolean();
    private volatile boolean closing;
    private BukkitTask periodicTask;

    public MoneyPresentationService(
            ShotzokCorePlugin plugin,
            ShotzokMoneyModule moneyModule,
            long ttlMillis,
            int topLimit
    ) {
        this(plugin, moneyModule, Clock.systemUTC(), ttlMillis, topLimit);
    }

    MoneyPresentationService(
            ShotzokCorePlugin plugin,
            ShotzokMoneyModule moneyModule,
            Clock clock,
            long ttlMillis,
            int topLimit
    ) {
        this.plugin = plugin;
        this.moneyModule = moneyModule;
        this.clock = clock;
        this.ttlMillis = Math.max(1_000L, Math.min(300_000L, ttlMillis));
        this.topLimit = Math.max(1, Math.min(HARD_TOP_LIMIT, topLimit));
    }

    public void start(long refreshTicks) {
        int loadedNames = 0;
        for (OfflinePlayer player : plugin.getServer().getOfflinePlayers()) {
            if (player.hasPlayedBefore() && player.getName() != null) {
                names.put(player.getUniqueId(), player.getName());
                if (++loadedNames >= HARD_PLAYER_CACHE_LIMIT) {
                    break;
                }
            }
        }
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        periodicTask = plugin.getServer().getScheduler().runTaskTimer(
                plugin,
                () -> {
                    refreshTop();
                    for (Player player : plugin.getServer().getOnlinePlayers()) {
                        names.put(player.getUniqueId(), player.getName());
                        refreshBalance(player.getUniqueId());
                    }
                    trim();
                },
                1L,
                Math.max(20L, Math.min(6_000L, refreshTicks)));
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        names.put(event.getPlayer().getUniqueId(), event.getPlayer().getName());
        refreshBalance(event.getPlayer().getUniqueId());
    }

    public Optional<MoneyAmount> cachedBalance(UUID playerId) {
        if (!ready()) {
            return Optional.empty();
        }
        CachedBalance cached = balances.get(playerId);
        if (cached == null || expired(cached.loadedAtMillis())) {
            refreshBalance(playerId);
            return Optional.empty();
        }
        return Optional.of(cached.amount());
    }

    public CompletableFuture<Optional<MoneyAmount>> refreshBalance(UUID playerId) {
        if (!ready()) {
            balances.remove(playerId);
            return CompletableFuture.completedFuture(Optional.empty());
        }
        synchronized (balanceRefreshes) {
            @SuppressWarnings("unchecked")
            CompletableFuture<Optional<MoneyAmount>> existing =
                    (CompletableFuture<Optional<MoneyAmount>>) balanceRefreshes.get(playerId);
            if (existing != null) {
                return existing;
            }
            MoneyService service = moneyModule.service().orElse(null);
            if (service == null) {
                return CompletableFuture.completedFuture(Optional.empty());
            }
            CompletableFuture<Optional<MoneyAmount>> future =
                    new CompletableFuture<>();
            balanceRefreshes.put(playerId, future);
            service.balance(playerId).whenComplete((result, failure) -> {
                Optional<MoneyAmount> projected = Optional.empty();
                if (!closing && failure == null && result != null
                        && result.status() == MoneyBalanceStatus.AVAILABLE
                        && result.balance().isPresent() && ready()) {
                    CachedBalance cached = new CachedBalance(
                            result.balance().orElseThrow(), clock.millis());
                    balances.put(playerId, cached);
                    projected = Optional.of(cached.amount());
                } else {
                    balances.remove(playerId);
                }
                balanceRefreshes.remove(playerId, future);
                future.complete(projected);
            });
            return future;
        }
    }

    /**
     * Refreshes a player after a confirmed authoritative mutation. If an older
     * read is already in flight, a second read is forced after it completes so
     * that the pre-mutation result cannot remain projected.
     */
    public CompletableFuture<Optional<MoneyAmount>> refreshBalanceAfterMutation(
            UUID playerId
    ) {
        Objects.requireNonNull(playerId, "playerId");
        CompletableFuture<?> existing;
        synchronized (balanceRefreshes) {
            existing = balanceRefreshes.get(playerId);
        }
        if (existing == null) {
            return refreshBalance(playerId);
        }
        return existing.handle((ignored, failure) -> null)
                .thenCompose(ignored -> refreshBalance(playerId));
    }

    public TopSnapshot topSnapshot() {
        TopSnapshot snapshot = top.get();
        if (!ready() || snapshot.expired(clock.millis(), ttlMillis)) {
            refreshTop();
            return TopSnapshot.unavailable();
        }
        return snapshot;
    }

    public void refreshTop() {
        if (!ready() || !topRefresh.compareAndSet(false, true)) {
            if (!ready()) {
                top.set(TopSnapshot.unavailable());
            }
            return;
        }
        submitTopRefresh();
    }

    private void submitTopRefresh() {
        MoneyService service = moneyModule.service().orElse(null);
        if (service == null) {
            topRefresh.set(false);
            topRefreshFollowUp.set(false);
            return;
        }
        service.topPlayerBalances(topLimit).whenComplete((result, failure) -> {
            try {
                if (closing || failure != null || result == null
                        || result.status() != MoneyBalanceStatus.AVAILABLE || !ready()) {
                    top.set(TopSnapshot.unavailable());
                    return;
                }
                List<Entry> entries = result.entries().stream()
                        .map(row -> new Entry(
                                row.playerId(),
                                displayName(row.playerId()),
                                row.balance()))
                        .toList();
                top.set(new TopSnapshot(true, entries, clock.millis()));
                for (MoneyPlayerBalance row : result.entries()) {
                    balances.put(row.playerId(), new CachedBalance(row.balance(), clock.millis()));
                }
            } finally {
                topRefresh.set(false);
                if (topRefreshFollowUp.getAndSet(false)) {
                    refreshTop();
                }
            }
        });
    }

    /** Forces a post-mutation leaderboard read even when an older read is active. */
    public void refreshTopAfterMutation() {
        if (!ready()) {
            top.set(TopSnapshot.unavailable());
            return;
        }
        if (!topRefresh.compareAndSet(false, true)) {
            topRefreshFollowUp.set(true);
            return;
        }
        submitTopRefresh();
    }

    public String displayName(UUID playerId) {
        return names.getOrDefault(playerId, playerId.toString().substring(0, 8));
    }

    public boolean ready() {
        return !closing && moneyModule.service()
                .map(service -> service.state() == MoneyServiceState.READY)
                .orElse(false);
    }

    private boolean expired(long loadedAt) {
        return clock.millis() - loadedAt > ttlMillis;
    }

    private void trim() {
        if (balances.size() > HARD_PLAYER_CACHE_LIMIT) {
            balances.entrySet().stream()
                    .filter(entry -> expired(entry.getValue().loadedAtMillis()))
                    .limit(balances.size() - HARD_PLAYER_CACHE_LIMIT)
                    .map(Map.Entry::getKey)
                    .toList()
                    .forEach(balances::remove);
        }
        if (names.size() > HARD_PLAYER_CACHE_LIMIT) {
            java.util.Set<UUID> online = plugin.getServer().getOnlinePlayers()
                    .stream().map(Player::getUniqueId)
                    .collect(java.util.stream.Collectors.toUnmodifiableSet());
            names.keySet().stream()
                    .filter(uuid -> !online.contains(uuid))
                    .limit(names.size() - HARD_PLAYER_CACHE_LIMIT)
                    .toList()
                    .forEach(names::remove);
        }
    }

    @Override
    public void close() {
        closing = true;
        if (periodicTask != null) {
            periodicTask.cancel();
        }
        balances.clear();
        names.clear();
        top.set(TopSnapshot.unavailable());
    }

    private record CachedBalance(MoneyAmount amount, long loadedAtMillis) {
    }

    public record Entry(UUID playerId, String name, MoneyAmount balance) {
    }

    public record TopSnapshot(boolean available, List<Entry> entries, long loadedAtMillis) {
        public TopSnapshot {
            entries = List.copyOf(entries);
        }

        public static TopSnapshot unavailable() {
            return new TopSnapshot(false, List.of(), 0L);
        }

        boolean expired(long now, long ttl) {
            return !available || now - loadedAtMillis > ttl;
        }
    }
}
