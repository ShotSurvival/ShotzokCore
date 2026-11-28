package com.shotzok.core;

import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerTeleportEvent.TeleportCause;
import org.bukkit.scheduler.BukkitTask;

/** Main-thread-owned, single-authority RTP request state machine. */
final class RtpRequestCoordinator {
    static final String INSTANT_PERMISSION = "shotzokcore.rtpportal.instant";
    static final String COOLDOWN_BYPASS_PERMISSION =
            "shotzokcore.rtpportal.cooldown.bypass";

    private final ShotzokCorePlugin plugin;
    private final RtpCooldownRepository cooldowns;
    private final Clock clock;
    private final BooleanSupplier mainThread;
    private final Consumer<Runnable> mainExecutor;
    private final Map<UUID, Session> sessions = new HashMap<>();
    // Infrastructure budgets, independent of how many players may wait for RTP.
    private static final int MAXIMUM_CHUNK_LOADS = 4;
    private static final int HEIGHT_CHECKS_PER_TICK = 32;
    private int maximumConcurrentRequests;
    private int maximumOutstandingChunkLoads;
    private int outstandingChunkLoads;
    private boolean closing;

    RtpRequestCoordinator(
            ShotzokCorePlugin plugin,
            RtpCooldownRepository cooldowns,
            int maximumConcurrentRequests
    ) {
        this(
                plugin,
                cooldowns,
                maximumConcurrentRequests,
                Clock.systemUTC(),
                Bukkit::isPrimaryThread,
                action -> plugin.getServer().getScheduler().runTask(plugin, action));
    }

    RtpRequestCoordinator(
            ShotzokCorePlugin plugin,
            RtpCooldownRepository cooldowns,
            int maximumConcurrentRequests,
            Clock clock,
            BooleanSupplier mainThread,
            Consumer<Runnable> mainExecutor
    ) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.cooldowns = Objects.requireNonNull(cooldowns, "cooldowns");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.mainThread = Objects.requireNonNull(mainThread, "mainThread");
        this.mainExecutor = Objects.requireNonNull(mainExecutor, "mainExecutor");
        updateCapacity(maximumConcurrentRequests);
    }

    void updateCapacity(int capacity) {
        requireMainThread();
        if (capacity < 1 || capacity > 1_024) {
            throw new IllegalArgumentException("Invalid RTP request capacity.");
        }
        maximumConcurrentRequests = capacity;
        maximumOutstandingChunkLoads = Math.min(capacity, MAXIMUM_CHUNK_LOADS);
    }

    RtpRequestResult request(Player player, RtpRequestSpec spec) {
        requireMainThread();
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(spec, "spec");
        if (closing || !cooldowns.ready()) {
            spec.feedback().unavailable(player);
            return RtpRequestResult.UNAVAILABLE;
        }
        if (sessions.containsKey(player.getUniqueId())) {
            spec.feedback().busy(player);
            return RtpRequestResult.BUSY;
        }
        long now = clock.millis();
        long remaining = cooldowns.remainingMillis(player.getUniqueId(), now);
        if (remaining > 0L && !player.hasPermission(COOLDOWN_BYPASS_PERMISSION)) {
            spec.feedback().cooldown(player, Math.max(1L, (remaining + 999L) / 1_000L));
            return RtpRequestResult.COOLDOWN;
        }
        if (sessions.size() >= maximumConcurrentRequests) {
            spec.feedback().unavailable(player);
            return RtpRequestResult.CAPACITY_REACHED;
        }
        World world = plugin.getServer().getWorld(spec.target().targetWorld());
        if (world == null) {
            spec.feedback().failed(player);
            return RtpRequestResult.MISSING_WORLD;
        }
        Session session = new Session(
                UUID.randomUUID(),
                UUID.randomUUID(),
                player,
                spec,
                world,
                player.getLocation().clone());
        sessions.put(player.getUniqueId(), session);
        int warmup = spec.target().warmupSeconds();
        if (player.hasPermission(INSTANT_PERMISSION)) {
            warmup = 0;
        }
        if (warmup > 0) {
            beginWarmup(session, warmup);
        }
        // Destination preparation overlaps the countdown, but never bypasses it.
        beginSearch(session, warmup);
        return RtpRequestResult.ACCEPTED;
    }

    boolean handleMove(Player player, Location from, Location to) {
        requireMainThread();
        Session session = sessions.get(player.getUniqueId());
        if (session == null || to == null) {
            return false;
        }
        if (session.warmupPending
                && TeleportMovement.hasMovedOneBlock(session.start, to)) {
            cancel(player.getUniqueId(), session, RtpCancellationReason.MOVED);
        } else if (session.state != RequestState.TELEPORTING
                && !session.spec.remainsEligible().test(to)) {
            cancel(player.getUniqueId(), session, RtpCancellationReason.MOVED);
        }
        return true;
    }

    void handleDamage(Player player) {
        cancelIf(
                player,
                session -> session.spec.target().cancelOnDamage(),
                RtpCancellationReason.DAMAGED);
    }

    void handleQuit(Player player, RtpCancellationReason reason) {
        requireMainThread();
        Session session = sessions.get(player.getUniqueId());
        if (session != null) {
            cancel(player.getUniqueId(), session, reason);
        }
    }

    void handleExternalTeleport(
            Player player,
            Location destination,
            TeleportCause cause
    ) {
        requireMainThread();
        Session session = sessions.get(player.getUniqueId());
        if (session == null) {
            return;
        }
        if (session.state == RequestState.TELEPORTING
                && cause == TeleportCause.PLUGIN) {
            return;
        }
        cancel(player.getUniqueId(), session, RtpCancellationReason.TELEPORTED);
    }

    void handleWorldChange(Player player) {
        requireMainThread();
        Session session = sessions.get(player.getUniqueId());
        if (session != null && session.state != RequestState.TELEPORTING) {
            cancel(
                    player.getUniqueId(),
                    session,
                    RtpCancellationReason.WORLD_CHANGED);
        }
    }

    boolean hasRequest(UUID playerId) {
        return sessions.containsKey(playerId);
    }

    int activeRequestCount() {
        return sessions.size();
    }

    void cancelAll(RtpCancellationReason reason) {
        requireMainThread();
        for (Session session : new ArrayList<>(sessions.values())) {
            cancel(session.player.getUniqueId(), session, reason);
        }
    }

    void close() {
        requireMainThread();
        closing = true;
        cancelAll(RtpCancellationReason.DISABLED);
    }

    private void beginWarmup(Session session, int warmup) {
        session.warmupPending = true;
        session.spec.feedback().warmup(session.player, warmup);
        session.warmupTask = plugin.getServer().getScheduler().runTaskLater(
                plugin,
                () -> {
                    if (!current(session)) {
                        return;
                    }
                    Location position = session.player.getLocation();
                    if (TeleportMovement.hasMovedOneBlock(session.start, position)
                            || !session.spec.remainsEligible().test(position)) {
                        cancel(
                                session.player.getUniqueId(),
                                session,
                                RtpCancellationReason.MOVED);
                        return;
                    }
                    session.warmupPending = false;
                    session.warmupTask = null;
                    cancelTask(session.countdownTask);
                    session.countdownTask = null;
                    if (session.state == RequestState.DESTINATION_READY) {
                        prepareTeleport(session, session.destination);
                    } else {
                        session.spec.feedback().searching(session.player);
                    }
                },
                warmup * 20L);
        if (warmup > 1) {
            session.countdownTask = plugin.getServer().getScheduler().runTaskTimer(
                    plugin,
                    new Runnable() {
                        private int remaining = warmup - 1;

                        @Override
                        public void run() {
                            if (!current(session) || !session.warmupPending
                                    || remaining <= 0) {
                                cancelTask(session.countdownTask);
                                session.countdownTask = null;
                                return;
                            }
                            session.spec.feedback().warmup(session.player, remaining--);
                        }
                    },
                    20L,
                    20L);
        }
    }

    private void beginSearch(Session session, int warmupSeconds) {
        if (!current(session)) {
            return;
        }
        session.state = RequestState.SEARCHING;
        session.timeoutTask = plugin.getServer().getScheduler().runTaskLater(
                plugin,
                () -> cancel(
                        session.player.getUniqueId(),
                        session,
                        RtpCancellationReason.TIMEOUT),
                (warmupSeconds + session.spec.timeoutSeconds()) * 20L);
        if (!session.warmupPending) {
            session.spec.feedback().searching(session.player);
        }
        nextCandidate(session);
    }

    private void nextCandidate(Session session) {
        if (!current(session) || session.state != RequestState.SEARCHING) {
            return;
        }
        if (session.attempts >= session.spec.maximumAttempts()) {
            fail(session);
            return;
        }
        if (outstandingChunkLoads >= maximumOutstandingChunkLoads) {
            later(session, () -> nextCandidate(session));
            return;
        }
        session.attempts++;
        RtpCoordinateSampler.Coordinate coordinate = RtpCoordinateSampler.sample(
                session.spec.target(), ThreadLocalRandom.current());
        if (!insideBorder(session.world, coordinate.x(), coordinate.z())) {
            later(session, () -> nextCandidate(session));
            return;
        }
        int chunkX = Math.floorDiv(coordinate.x(), 16);
        int chunkZ = Math.floorDiv(coordinate.z(), 16);
        loadChunk(session, chunkX, chunkZ, chunk -> evaluateCandidate(session, chunk, coordinate));
    }

    private void loadChunk(Session session, int chunkX, int chunkZ, Consumer<Chunk> loaded) {
        if (!current(session)) {
            return;
        }
        if (outstandingChunkLoads >= maximumOutstandingChunkLoads) {
            later(session, () -> loadChunk(session, chunkX, chunkZ, loaded));
            return;
        }
        outstandingChunkLoads++;
        try {
            // engine.generate-chunks=false: a never-generated chunk completes
            // with null below and counts as a failed attempt, never generated.
            session.world.getChunkAtAsync(chunkX, chunkZ, session.spec.generateChunks())
                    .whenComplete((chunk, failure) -> onMain(() -> {
                        outstandingChunkLoads = Math.max(0, outstandingChunkLoads - 1);
                        if (!current(session)) {
                            return;
                        }
                        if (failure != null || chunk == null || !chunk.isLoaded()) {
                            retryCandidate(session);
                            return;
                        }
                        try {
                            retainChunk(session, chunkX, chunkZ, chunk);
                            loaded.accept(chunk);
                        } catch (RuntimeException exception) {
                            plugin.getLogger().log(Level.WARNING, "RTP destination preparation failed.", exception);
                            unavailable(session);
                        }
                    }));
        } catch (RuntimeException failure) {
            outstandingChunkLoads = Math.max(0, outstandingChunkLoads - 1);
            if (current(session)) {
                retryCandidate(session);
            }
        }
    }

    private void retryCandidate(Session session) {
        releaseChunks(session);
        session.state = RequestState.SEARCHING;
        later(session, () -> nextCandidate(session));
    }

    private void later(Session session, Runnable action) {
        session.workTask = plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
            session.workTask = null;
            if (current(session)) {
                action.run();
            }
        }, 1L);
    }

    private void evaluateCandidate(
            Session session,
            Chunk chunk,
            RtpCoordinateSampler.Coordinate coordinate
    ) {
        requireMainThread();
        if (!current(session) || !chunk.isLoaded()) {
            if (current(session)) {
                retryCandidate(session);
            }
            return;
        }
        int maximumY = maximumSearchY(session.world, session.spec.target(), coordinate.x(), coordinate.z());
        scanCandidate(session, coordinate, maximumY);
    }

    private void scanCandidate(Session session, RtpCoordinateSampler.Coordinate coordinate, int nextY) {
        if (!current(session)) {
            return;
        }
        if (session.chunks.values().stream().anyMatch(chunk -> !chunk.isLoaded())) {
            retryCandidate(session);
            return;
        }
        int minimumY = session.spec.safety().minimumTeleportY(
                session.world.getMinHeight(), session.spec.target().minimumY());
        int lastY = Math.max(minimumY, nextY - HEIGHT_CHECKS_PER_TICK + 1);
        Location safe = scanColumn(session.world, session.spec.safety(), coordinate.x(), coordinate.z(), lastY, nextY);
        if (safe != null) {
            session.destination = safe;
            session.state = RequestState.LOADING_DESTINATION;
            loadSurroundings(session, 0);
        } else if (lastY > minimumY) {
            later(session, () -> scanCandidate(session, coordinate, lastY - 1));
        } else {
            retryCandidate(session);
        }
    }

    private void loadSurroundings(Session session, int index) {
        if (!current(session)) {
            return;
        }
        if (index == 9) {
            session.state = RequestState.DESTINATION_READY;
            prepareTeleport(session, session.destination);
            return;
        }
        int chunkX = Math.floorDiv(session.destination.getBlockX(), 16) + index % 3 - 1;
        int chunkZ = Math.floorDiv(session.destination.getBlockZ(), 16) + index / 3 - 1;
        if (session.chunks.containsKey(new ChunkKey(session.world, chunkX, chunkZ))) {
            loadSurroundings(session, index + 1);
            return;
        }
        // One load at a time per request; cached completions also yield to the next tick.
        loadChunk(session, chunkX, chunkZ,
                chunk -> later(session, () -> loadSurroundings(session, index + 1)));
    }

    static Location safeLocation(
            World world,
            RtpTargetProfile target,
            RtpSafetySnapshot safety,
            int x,
            int z
    ) {
        if (!insideBorder(world, x, z)) {
            return null;
        }
        int minimumY = safety.minimumTeleportY(
                world.getMinHeight(), target.minimumY());
        int maximumY = maximumSearchY(world, target, x, z);
        return scanColumn(world, safety, x, z, minimumY, maximumY);
    }

    private static boolean insideBorder(World world, int x, int z) {
        return world.getWorldBorder().isInside(new Location(world, x + 0.5D, 0, z + 0.5D));
    }

    private static int maximumSearchY(World world, RtpTargetProfile target, int x, int z) {
        // WORLD_SURFACE includes leaves and fluids; the existing safety policy still decides.
        return Math.min(Math.min(world.getMaxHeight() - 2, target.maximumY()),
                world.getHighestBlockYAt(x, z, HeightMap.WORLD_SURFACE) + 1);
    }

    private static Location scanColumn(World world, RtpSafetySnapshot safety,
                                       int x, int z, int minimumY, int maximumY) {
        for (int y = maximumY; y >= minimumY; y--) {
            if (safety.safe(
                    world.getBlockAt(x, y - 1, z),
                    world.getBlockAt(x, y, z),
                    world.getBlockAt(x, y + 1, z))) {
                return new Location(world, x + 0.5D, y, z + 0.5D);
            }
        }
        return null;
    }

    private void prepareTeleport(Session session, Location destination) {
        if (!current(session) || session.warmupPending
                || session.state != RequestState.DESTINATION_READY) {
            return;
        }
        session.state = RequestState.PREPARING_COOLDOWN;
        session.destination = destination.clone();
        int seconds = session.spec.target().cooldownSeconds();
        if (seconds <= 0) {
            teleport(session);
            return;
        }
        long now = clock.millis();
        long expiresAt = Math.addExact(now, Math.multiplyExact((long) seconds, 1_000L));
        session.cooldownPreparationSubmitted = true;
        cooldowns.prepare(
                        session.player.getUniqueId(),
                        session.cooldownOperationId,
                        expiresAt,
                        now)
                .whenComplete((prepared, failure) -> onMain(() -> {
                    if (!current(session)) {
                        if (failure == null && Boolean.TRUE.equals(prepared)) {
                            abortPrepared(session);
                        }
                        return;
                    }
                    if (failure != null || !Boolean.TRUE.equals(prepared)) {
                        plugin.getLogger().log(
                                Level.WARNING,
                                "RTP cooldown preparation failed; teleport was not attempted.",
                                failure);
                        unavailable(session);
                        return;
                    }
                    teleport(session);
                }));
    }

    private void teleport(Session session) {
        if (!current(session) || session.destination == null) {
            return;
        }
        if (!session.spec.remainsEligible().test(session.player.getLocation())
                || !destinationStillSafe(session)) {
            fail(session);
            return;
        }
        // The 3x3 destination is already loaded and leased. Keep the actual move
        // synchronous so no uncancellable teleportAsync continuation can move a stale session.
        Location orientation = session.player.getLocation();
        session.destination.setYaw(orientation.getYaw());
        session.destination.setPitch(orientation.getPitch());
        session.state = RequestState.TELEPORTING;
        boolean teleported;
        try {
            teleported = session.player.teleport(session.destination, TeleportCause.PLUGIN);
        } catch (RuntimeException failure) {
            // An exception does not prove the move never happened. Keep the
            // durable PREPARED cooldown effective until expiry, as for a crash.
            session.cooldownPreparationSubmitted = false;
            plugin.getLogger().log(Level.WARNING,
                    "RTP teleport outcome unknown; any prepared cooldown remains fail-closed.", failure);
            unavailable(session);
            return;
        }
        if (!teleported) {
            abortPrepared(session);
            fail(session);
            return;
        }
        sessions.remove(session.player.getUniqueId(), session);
        cancelTasks(session);
        releaseChunks(session);
        if (session.cooldownPreparationSubmitted) {
            cooldowns.commit(
                            session.player.getUniqueId(),
                            session.cooldownOperationId,
                            clock.millis())
                    .whenComplete((committed, failure) -> {
                        if (failure != null || !Boolean.TRUE.equals(committed)) {
                            plugin.getLogger().log(
                                    Level.SEVERE,
                                    "RTP cooldown acknowledgement failed after teleport; "
                                            + "the durable PREPARED cooldown remains fail-closed.",
                                    failure);
                        }
                    });
        }
        plugin.analyticsAction(session.player, "rtp-completed");
        session.spec.feedback().success(session.player, session.destination.clone());
    }

    private void fail(Session session) {
        if (!sessions.remove(session.player.getUniqueId(), session)) {
            return;
        }
        cancelTasks(session);
        releaseChunks(session);
        abortPrepared(session);
        session.spec.feedback().failed(session.player);
    }

    private void unavailable(Session session) {
        if (!sessions.remove(session.player.getUniqueId(), session)) {
            return;
        }
        cancelTasks(session);
        releaseChunks(session);
        abortPrepared(session);
        session.spec.feedback().unavailable(session.player);
    }

    private void cancelIf(
            Player player,
            java.util.function.Predicate<Session> condition,
            RtpCancellationReason reason
    ) {
        requireMainThread();
        Session session = sessions.get(player.getUniqueId());
        if (session != null && condition.test(session)) {
            cancel(player.getUniqueId(), session, reason);
        }
    }

    private void cancel(UUID playerId, Session session, RtpCancellationReason reason) {
        requireMainThread();
        if (!sessions.remove(playerId, session)) {
            return;
        }
        cancelTasks(session);
        releaseChunks(session);
        abortPrepared(session);
        if (reason == RtpCancellationReason.MOVED
                || reason == RtpCancellationReason.DAMAGED
                || reason == RtpCancellationReason.TIMEOUT) {
            session.spec.feedback().cancelled(session.player, reason);
        }
    }

    private void abortPrepared(Session session) {
        if (!session.cooldownPreparationSubmitted) {
            return;
        }
        session.cooldownPreparationSubmitted = false;
        cooldowns.abort(session.player.getUniqueId(), session.cooldownOperationId)
                .whenComplete((ignored, failure) -> {
                    if (failure != null) {
                        plugin.getLogger().log(
                                Level.SEVERE,
                                "Could not abort an unconsumed RTP cooldown preparation; "
                                        + "it remains fail-closed until expiry.",
                                failure);
                    }
                });
    }

    private boolean current(Session session) {
        return !closing
                && session.player.isOnline()
                && sessions.get(session.player.getUniqueId()) == session;
    }

    private void cancelTasks(Session session) {
        cancelTask(session.warmupTask);
        cancelTask(session.countdownTask);
        cancelTask(session.timeoutTask);
        cancelTask(session.workTask);
        session.warmupTask = null;
        session.countdownTask = null;
        session.timeoutTask = null;
        session.workTask = null;
    }

    private boolean destinationStillSafe(Session session) {
        Location destination = session.destination;
        if (session.chunks.size() != 9 || session.chunks.values().stream().anyMatch(chunk -> !chunk.isLoaded())
                || !insideBorder(session.world, destination.getBlockX(), destination.getBlockZ())) {
            return false;
        }
        int y = destination.getBlockY();
        return scanColumn(session.world, session.spec.safety(),
                destination.getBlockX(), destination.getBlockZ(), y, y) != null;
    }

    private void retainChunk(Session session, int x, int z, Chunk chunk) {
        ChunkKey key = new ChunkKey(session.world, x, z);
        if (session.chunks.containsKey(key)) {
            return;
        }
        plugin.chunkTickets().retain(session.world, x, z, session);
        session.chunks.put(key, chunk);
    }

    private void releaseChunks(Session session) {
        plugin.chunkTickets().release(session);
        session.chunks.clear();
    }

    private record ChunkKey(World world, int x, int z) { }

    private static void cancelTask(BukkitTask task) {
        if (task != null) {
            task.cancel();
        }
    }

    private void onMain(Runnable action) {
        if (!plugin.isEnabled() || closing) {
            return;
        }
        if (mainThread.getAsBoolean()) {
            action.run();
        } else {
            mainExecutor.accept(action);
        }
    }

    private void requireMainThread() {
        if (!mainThread.getAsBoolean()) {
            throw new IllegalStateException("RTP coordinator must run on the Paper main thread.");
        }
    }

    private enum RequestState {
        SEARCHING,
        LOADING_DESTINATION,
        DESTINATION_READY,
        PREPARING_COOLDOWN,
        TELEPORTING
    }

    private static final class Session {
        private final UUID token;
        private final UUID cooldownOperationId;
        private final Player player;
        private final RtpRequestSpec spec;
        private final World world;
        private final Location start;
        private RequestState state;
        private int attempts;
        private Location destination;
        private boolean warmupPending;
        private boolean cooldownPreparationSubmitted;
        private BukkitTask warmupTask;
        private BukkitTask countdownTask;
        private BukkitTask timeoutTask;
        private BukkitTask workTask;
        private final Map<ChunkKey, Chunk> chunks = new LinkedHashMap<>();

        private Session(
                UUID token,
                UUID cooldownOperationId,
                Player player,
                RtpRequestSpec spec,
                World world,
                Location start
        ) {
            this.token = token;
            this.cooldownOperationId = cooldownOperationId;
            this.player = player;
            this.spec = spec;
            this.world = world;
            this.start = start;
        }
    }
}
