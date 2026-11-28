package com.shotzok.challenges.persistence;

import com.shotzok.challenges.phase3.ChallengeClaimAcknowledgement;
import com.shotzok.challenges.phase3.ChallengeClaimRequest;
import com.shotzok.challenges.phase3.ChallengeClaimResult;
import com.shotzok.challenges.phase3.ChallengeClaimSnapshot;
import com.shotzok.challenges.phase3.ChallengeCycleSnapshot;
import com.shotzok.challenges.phase3.ChallengeIntegrityReport;
import com.shotzok.challenges.phase3.ChallengeMutationResult;
import com.shotzok.challenges.phase3.ChallengePhase3Config;
import com.shotzok.challenges.phase3.ChallengePhase3Service;
import com.shotzok.challenges.phase3.ChallengePhase3State;
import com.shotzok.challenges.phase3.ChallengePlayerResetSnapshot;
import com.shotzok.challenges.phase3.ChallengeProgressSnapshot;
import com.shotzok.challenges.phase3.ChallengeReceiptDecision;
import com.shotzok.challenges.phase3.ChallengeSelectionEvent;
import com.shotzok.challenges.phase3.ChallengeShutdownReport;
import com.shotzok.challenges.phase3.ChallengeStartupResult;
import com.shotzok.challenges.phase3.ChallengeStreamStateSnapshot;
import com.shotzok.economy.sell.CompletedSellOutboxEvent;
import com.shotzok.economy.sell.CompletedSellStreamHead;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Single-writer isolated SQLite implementation for Phase 3 sell Challenges.
 *
 * <p>The constructor receives the ShotzokCore data root; the database path is
 * always {@code data/challenges/sell-challenges-keys.db} below that root.</p>
 */
public final class SQLiteChallengePhase3Service implements ChallengePhase3Service {
    private final Object lifecycleLock = new Object();
    private final ChallengePhase3Config config;
    private final Logger logger;
    private final SqliteChallengePhase3Store store;
    private final ThreadPoolExecutor executor;
    private final ExecutorService completionExecutor;
    private final AtomicReference<ChallengePhase3State> state =
            new AtomicReference<>(ChallengePhase3State.NEW);
    private final AtomicLong acceptedOperations = new AtomicLong();
    private final AtomicLong completedOperations = new AtomicLong();
    private final AtomicLong rejectedOperations = new AtomicLong();
    private final AtomicBoolean forcedShutdown = new AtomicBoolean();
    private final AtomicReference<CompletableFuture<?>> activeOperationFuture =
            new AtomicReference<>();
    private final CompletableFuture<ChallengeStartupResult> startupFuture =
            new CompletableFuture<>();
    private final CountDownLatch shutdownCompleted = new CountDownLatch(1);
    private CompletableFuture<ChallengeShutdownReport> shutdownFuture;

    public SQLiteChallengePhase3Service(
            Path shotzokCoreDataFolder,
            ChallengePhase3Config config,
            Logger logger
    ) {
        this(
                shotzokCoreDataFolder,
                config,
                logger,
                Clock.systemUTC(),
                ChallengeStoreFaultInjector.NONE);
    }

    SQLiteChallengePhase3Service(
            Path shotzokCoreDataFolder,
            ChallengePhase3Config config,
            Logger logger,
            Clock clock,
            ChallengeStoreFaultInjector faultInjector
    ) {
        this.config = Objects.requireNonNull(config, "config");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.store = new SqliteChallengePhase3Store(
                Objects.requireNonNull(shotzokCoreDataFolder, "shotzokCoreDataFolder"),
                config,
                logger,
                Objects.requireNonNull(clock, "clock"),
                Objects.requireNonNull(faultInjector, "faultInjector"));
        this.executor = new ThreadPoolExecutor(
                1,
                1,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(config.queueCapacity()),
                Thread.ofPlatform()
                        .daemon(true)
                        .name("shotzok-challenge-db-", 0L)
                        .factory(),
                new ThreadPoolExecutor.AbortPolicy());
        this.completionExecutor = Executors.newThreadPerTaskExecutor(
                Thread.ofVirtual()
                        .name("shotzok-challenge-result-", 0L)
                        .factory());
    }

    @Override
    public CompletableFuture<ChallengeStartupResult> start() {
        synchronized (lifecycleLock) {
            if (state.get() != ChallengePhase3State.NEW) {
                return startupFuture;
            }
            state.set(ChallengePhase3State.STARTING);
            try {
                executor.execute(new StartupTask());
            } catch (RejectedExecutionException exception) {
                state.set(ChallengePhase3State.FAILED);
                startupFuture.complete(new ChallengeStartupResult(
                        ChallengePhase3State.FAILED,
                        store.databasePath(),
                        Optional.empty(),
                        "STARTUP_REJECTED"));
            }
            return startupFuture;
        }
    }

    @Override
    public ChallengePhase3State state() {
        return state.get();
    }

    @Override
    public CompletableFuture<ChallengeStreamStateSnapshot> bindSource(
            CompletedSellStreamHead sourceHead,
            long activationCutoff
    ) {
        Objects.requireNonNull(sourceHead, "sourceHead");
        if (activationCutoff < 0L || activationCutoff > sourceHead.highWatermark()) {
            throw new IllegalArgumentException(
                    "Challenge activation cutoff must be within the source stream.");
        }
        return submit(() -> {
            ChallengeStreamStateSnapshot snapshot =
                    store.bindSource(sourceHead, activationCutoff);
            if (snapshot.state() == ChallengePhase3State.FAILED) {
                state.set(ChallengePhase3State.FAILED);
            }
            return snapshot;
        });
    }

    @Override
    public CompletableFuture<Optional<ChallengeStreamStateSnapshot>> streamState() {
        return submit(store::streamState);
    }

    @Override
    public CompletableFuture<ChallengeMutationResult> installCycle(
            ChallengeCycleSnapshot cycle
    ) {
        Objects.requireNonNull(cycle, "cycle");
        return submit(() -> store.installCycle(cycle));
    }

    @Override
    public CompletableFuture<ChallengeMutationResult> installCycleWithSelection(
            ChallengeCycleSnapshot cycle,
            ChallengeSelectionEvent selection
    ) {
        Objects.requireNonNull(cycle, "cycle");
        Objects.requireNonNull(selection, "selection");
        return submit(() -> store.installCycleWithSelection(cycle, selection));
    }

    @Override
    public CompletableFuture<Optional<ChallengeCycleSnapshot>> cycle(String cycleId) {
        Objects.requireNonNull(cycleId, "cycleId");
        return submit(() -> store.cycle(cycleId));
    }

    @Override
    public CompletableFuture<Optional<ChallengeCycleSnapshot>> cycleAt(
            Instant timestamp
    ) {
        Objects.requireNonNull(timestamp, "timestamp");
        return submit(() -> store.cycleAt(timestamp));
    }

    @Override
    public CompletableFuture<ChallengeMutationResult> appendSelection(
            ChallengeSelectionEvent selection
    ) {
        Objects.requireNonNull(selection, "selection");
        return submit(() -> store.appendSelection(selection));
    }

    @Override
    public CompletableFuture<Optional<ChallengeSelectionEvent>> effectiveSelection(
            String cycleId,
            Instant timestamp
    ) {
        Objects.requireNonNull(cycleId, "cycleId");
        Objects.requireNonNull(timestamp, "timestamp");
        return submit(() -> store.effectiveSelection(cycleId, timestamp));
    }

    @Override
    public CompletableFuture<ChallengeMutationResult> setPin(
            UUID playerId,
            String cycleId,
            Optional<String> definitionId
    ) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(cycleId, "cycleId");
        Optional<String> safeDefinition = definitionId == null
                ? Optional.empty()
                : definitionId;
        return submit(() -> store.setPin(playerId, cycleId, safeDefinition));
    }

    @Override
    public CompletableFuture<ChallengeMutationResult> preparePlayerReset(
            UUID resetId,
            UUID playerId,
            CompletedSellStreamHead sourceHead
    ) {
        Objects.requireNonNull(resetId, "resetId");
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(sourceHead, "sourceHead");
        return submit(() -> store.preparePlayerReset(
                resetId,
                playerId,
                sourceHead));
    }

    @Override
    public CompletableFuture<ChallengeMutationResult> completePlayerReset(
            UUID resetId,
            UUID playerId
    ) {
        Objects.requireNonNull(resetId, "resetId");
        Objects.requireNonNull(playerId, "playerId");
        return submit(() -> store.completePlayerReset(resetId, playerId));
    }

    @Override
    public CompletableFuture<List<ChallengePlayerResetSnapshot>>
            pendingPlayerResets(int limit) {
        if (limit < 1 || limit > 1_000) {
            throw new IllegalArgumentException(
                    "Pending player reset limit must be between 1 and 1000.");
        }
        return submit(() -> store.pendingPlayerResets(limit));
    }

    @Override
    public CompletableFuture<ChallengeReceiptDecision> consume(
            CompletedSellStreamHead sourceHead,
            CompletedSellOutboxEvent event
    ) {
        Objects.requireNonNull(sourceHead, "sourceHead");
        Objects.requireNonNull(event, "event");
        return submit(() -> store.consume(sourceHead, event));
    }

    @Override
    public CompletableFuture<Optional<ChallengeReceiptDecision>> decision(
            long outboxSequence
    ) {
        if (outboxSequence <= 0L) {
            throw new IllegalArgumentException(
                    "Challenge decision sequence must be positive.");
        }
        return submit(() -> store.decision(outboxSequence));
    }

    @Override
    public CompletableFuture<List<ChallengeProgressSnapshot>> progress(
            UUID playerId,
            String cycleId
    ) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(cycleId, "cycleId");
        return submit(() -> store.progress(playerId, cycleId));
    }

    @Override
    public CompletableFuture<List<ChallengeProgressSnapshot>> claimableProgress(
            UUID playerId,
            int limit
    ) {
        Objects.requireNonNull(playerId, "playerId");
        if (limit < 1 || limit > 1_000) {
            throw new IllegalArgumentException(
                    "Claimable Challenge progress limit must be between 1 and 1000.");
        }
        return submit(() -> store.claimableProgress(playerId, limit));
    }

    @Override
    public CompletableFuture<ChallengeClaimResult> prepareClaim(
            ChallengeClaimRequest request
    ) {
        Objects.requireNonNull(request, "request");
        return submit(() -> store.prepareClaim(request));
    }

    @Override
    public CompletableFuture<ChallengeClaimResult> acknowledgeClaim(
            ChallengeClaimAcknowledgement acknowledgement
    ) {
        Objects.requireNonNull(acknowledgement, "acknowledgement");
        return submit(() -> store.acknowledgeClaim(acknowledgement));
    }

    @Override
    public CompletableFuture<Optional<ChallengeClaimSnapshot>> claim(UUID claimId) {
        Objects.requireNonNull(claimId, "claimId");
        return submit(() -> store.claim(claimId));
    }

    @Override
    public CompletableFuture<Optional<ChallengeClaimSnapshot>>
            latestAcknowledgedClaim(UUID playerId) {
        Objects.requireNonNull(playerId, "playerId");
        return submit(() -> store.latestAcknowledgedClaim(playerId));
    }

    @Override
    public CompletableFuture<List<ChallengeClaimSnapshot>> pendingClaims(int limit) {
        if (limit < 1 || limit > 1_000) {
            throw new IllegalArgumentException(
                    "Pending Challenge claim limit must be between 1 and 1000.");
        }
        return submit(() -> store.pendingClaims(limit));
    }

    @Override
    public CompletableFuture<List<ChallengeClaimSnapshot>> pendingClaims(
            UUID playerId,
            int limit
    ) {
        Objects.requireNonNull(playerId, "playerId");
        if (limit < 1 || limit > 1_000) {
            throw new IllegalArgumentException(
                    "Pending Challenge claim limit must be between 1 and 1000.");
        }
        return submit(() -> store.pendingClaims(playerId, limit));
    }

    @Override
    public CompletableFuture<ChallengeIntegrityReport> integrityReport() {
        return submit(() -> {
            ChallengeIntegrityReport report = store.integrityReport();
            if (!report.healthy()) {
                state.set(ChallengePhase3State.FAILED);
            }
            return report;
        });
    }

    @Override
    public CompletableFuture<ChallengeShutdownReport> shutdown() {
        synchronized (lifecycleLock) {
            if (shutdownFuture != null) {
                return shutdownFuture;
            }
            shutdownFuture = new CompletableFuture<>();
            ChallengePhase3State current = state.getAndSet(
                    ChallengePhase3State.CLOSING);
            if (current == ChallengePhase3State.CLOSED) {
                state.set(ChallengePhase3State.CLOSED);
                shutdownFuture.complete(shutdownReport(false));
                shutdownCompleted.countDown();
                return shutdownFuture;
            }
            CompletableFuture<ChallengeShutdownReport> result = shutdownFuture;
            Thread coordinator = Thread.ofPlatform()
                    .daemon(true)
                    .name("shotzok-challenge-shutdown")
                    .unstarted(() -> coordinateShutdown(result));
            coordinator.start();
            return result;
        }
    }

    @Override
    public ChallengeShutdownReport shutdownAndAwait() {
        CompletableFuture<ChallengeShutdownReport> requested = shutdown();
        long waitMillis = Math.addExact(
                Math.multiplyExact(
                        (long) config.shutdownTimeoutMillis(),
                        2L),
                Math.addExact(
                        (long) config.busyTimeoutMillis(),
                        5_000L));
        boolean interrupted = false;
        boolean completed = false;
        long deadline = System.nanoTime()
                + TimeUnit.MILLISECONDS.toNanos(waitMillis);
        while (!completed) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0L) {
                break;
            }
            try {
                completed = shutdownCompleted.await(
                        remaining,
                        TimeUnit.NANOSECONDS);
            } catch (InterruptedException exception) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        if (!completed) {
            throw new IllegalStateException(
                    "Challenge persistence exceeded its bounded plugin "
                            + "shutdown barrier.");
        }
        ChallengeShutdownReport report = requested.getNow(null);
        if (report == null) {
            throw new IllegalStateException(
                    "Challenge persistence completed shutdown without a report.");
        }
        return report;
    }

    private void coordinateShutdown(
            CompletableFuture<ChallengeShutdownReport> result
    ) {
        boolean interrupted = false;
        boolean terminated = false;
        try {
            executor.shutdown();
            terminated = executor.awaitTermination(
                    config.shutdownTimeoutMillis(),
                    TimeUnit.MILLISECONDS);
            if (!terminated) {
                forcedShutdown.set(true);
                rejectAbandoned(executor.shutdownNow());
                terminated = executor.awaitTermination(
                        config.shutdownTimeoutMillis(),
                        TimeUnit.MILLISECONDS);
            }
        } catch (InterruptedException exception) {
            interrupted = true;
            forcedShutdown.set(true);
            rejectAbandoned(executor.shutdownNow());
        } finally {
            if (!terminated && executor.isTerminated()) {
                terminated = true;
            }
            if (terminated) {
                closeStoreSafely();
            } else {
                forcedShutdown.set(true);
                failActiveOperationForShutdown();
                deferStoreCloseUntilWorkerStops();
                logger.severe(
                        "Challenge persistence worker ignored the bounded "
                                + "shutdown interrupt. Shutdown returned forced; "
                                + "the daemon cleanup will retain the database "
                                + "lock until that operation exits.");
            }
            drainResultDeliveries();
            state.set(ChallengePhase3State.CLOSED);
            result.complete(shutdownReport(forcedShutdown.get()));
            shutdownCompleted.countDown();
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void drainResultDeliveries() {
        boolean interrupted = false;
        boolean terminated = false;
        completionExecutor.shutdown();
        try {
            terminated = completionExecutor.awaitTermination(
                    config.shutdownTimeoutMillis(),
                    TimeUnit.MILLISECONDS);
            if (!terminated) {
                forcedShutdown.set(true);
                completionExecutor.shutdownNow();
                terminated = completionExecutor.awaitTermination(
                        config.shutdownTimeoutMillis(),
                        TimeUnit.MILLISECONDS);
            }
        } catch (InterruptedException exception) {
            interrupted = true;
            forcedShutdown.set(true);
            completionExecutor.shutdownNow();
        }
        if (!terminated && completionExecutor.isTerminated()) {
            terminated = true;
        }
        if (!terminated) {
            forcedShutdown.set(true);
            logger.severe(
                    "Challenge result delivery exceeded the bounded shutdown "
                            + "deadline. Database durability is established, "
                            + "but a callback ignored interruption.");
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private void failActiveOperationForShutdown() {
        CompletableFuture<?> active = activeOperationFuture.get();
        if (active != null) {
            active.completeExceptionally(new IllegalStateException(
                    "Challenge persistence operation outcome is unknown after "
                            + "the bounded shutdown deadline "
                            + "[COMMIT_OUTCOME_UNKNOWN]."));
        }
        startupFuture.complete(new ChallengeStartupResult(
                ChallengePhase3State.FAILED,
                store.databasePath(),
                Optional.empty(),
                "STARTUP_OUTCOME_UNKNOWN_AFTER_SHUTDOWN"));
    }

    private void deferStoreCloseUntilWorkerStops() {
        Thread.ofPlatform()
                .daemon(true)
                .name("shotzok-challenge-deferred-close")
                .start(() -> {
                    boolean interrupted = false;
                    while (!executor.isTerminated()) {
                        try {
                            executor.awaitTermination(60L, TimeUnit.SECONDS);
                        } catch (InterruptedException exception) {
                            interrupted = true;
                        }
                    }
                    closeStoreSafely();
                    if (interrupted) {
                        Thread.currentThread().interrupt();
                    }
                });
    }

    private void rejectAbandoned(List<Runnable> abandoned) {
        for (Runnable task : abandoned) {
            if (task instanceof ShutdownRejectable rejectable) {
                rejectable.rejectForShutdown();
            } else {
                logger.warning(
                        "Challenge persistence discarded an unknown queued task during shutdown.");
            }
        }
    }

    private void closeStoreSafely() {
        try {
            store.close();
        } catch (ChallengeStoreException exception) {
            logger.log(
                    Level.SEVERE,
                    "Could not close isolated Challenge persistence cleanly.",
                    exception);
        }
    }

    private ChallengeShutdownReport shutdownReport(boolean forced) {
        return new ChallengeShutdownReport(
                ChallengePhase3State.CLOSED,
                acceptedOperations.get(),
                completedOperations.get(),
                rejectedOperations.get(),
                forced);
    }

    private <T> CompletableFuture<T> submit(StoreOperation<T> operation) {
        CompletableFuture<T> future = new CompletableFuture<>();
        synchronized (lifecycleLock) {
            if (state.get() != ChallengePhase3State.READY) {
                rejectedOperations.incrementAndGet();
                future.completeExceptionally(new IllegalStateException(
                        "Challenge persistence unavailable [SERVICE_"
                                + state.get().name() + "]."));
                return future;
            }
            try {
                acceptedOperations.incrementAndGet();
                executor.execute(new QueuedStoreOperation<>(future, operation));
            } catch (RejectedExecutionException exception) {
                acceptedOperations.decrementAndGet();
                rejectedOperations.incrementAndGet();
                future.completeExceptionally(new IllegalStateException(
                        "Challenge persistence queue is full.",
                        exception));
            }
        }
        return future;
    }

    private <T> void deliver(CompletableFuture<T> future, T value) {
        try {
            completionExecutor.execute(() -> future.complete(value));
        } catch (RejectedExecutionException exception) {
            future.complete(value);
        }
    }

    private void fail(CompletableFuture<?> future, Throwable failure) {
        try {
            completionExecutor.execute(() -> future.completeExceptionally(failure));
        } catch (RejectedExecutionException exception) {
            future.completeExceptionally(failure);
        }
    }

    private final class StartupTask implements Runnable, ShutdownRejectable {
        private final AtomicBoolean claimed = new AtomicBoolean();

        @Override
        public void run() {
            if (!claimed.compareAndSet(false, true)) {
                return;
            }
            activeOperationFuture.set(startupFuture);
            try {
                ChallengeIntegrityReport report = store.open();
                if (state.compareAndSet(
                        ChallengePhase3State.STARTING,
                        ChallengePhase3State.READY)) {
                    deliver(startupFuture, new ChallengeStartupResult(
                            ChallengePhase3State.READY,
                            store.databasePath(),
                            Optional.of(report),
                            ""));
                } else {
                    deliver(startupFuture, new ChallengeStartupResult(
                            ChallengePhase3State.FAILED,
                            store.databasePath(),
                            Optional.of(report),
                            "STARTUP_CANCELLED_BY_SHUTDOWN"));
                }
            } catch (ChallengeStoreException exception) {
                state.compareAndSet(
                        ChallengePhase3State.STARTING,
                        ChallengePhase3State.FAILED);
                logger.log(
                        Level.SEVERE,
                        "Isolated Challenge persistence failed startup.",
                        exception);
                deliver(startupFuture, new ChallengeStartupResult(
                        ChallengePhase3State.FAILED,
                        store.databasePath(),
                        Optional.empty(),
                        exception.failureCode()));
            } finally {
                activeOperationFuture.compareAndSet(startupFuture, null);
            }
        }

        @Override
        public void rejectForShutdown() {
            if (claimed.compareAndSet(false, true)) {
                deliver(startupFuture, new ChallengeStartupResult(
                        ChallengePhase3State.FAILED,
                        store.databasePath(),
                        Optional.empty(),
                        "STARTUP_CANCELLED_BY_SHUTDOWN"));
            }
        }
    }

    private final class QueuedStoreOperation<T>
            implements Runnable, ShutdownRejectable {
        private final CompletableFuture<T> future;
        private final StoreOperation<T> operation;
        private final AtomicBoolean claimed = new AtomicBoolean();

        private QueuedStoreOperation(
                CompletableFuture<T> future,
                StoreOperation<T> operation
        ) {
            this.future = future;
            this.operation = operation;
        }

        @Override
        public void run() {
            if (!claimed.compareAndSet(false, true)) {
                return;
            }
            activeOperationFuture.set(future);
            try {
                if (state.get() == ChallengePhase3State.FAILED) {
                    fail(future, new IllegalStateException(
                            "Challenge persistence failed before queued operation execution."));
                    return;
                }
                deliver(future, operation.run());
            } catch (ChallengeStoreException exception) {
                if (exception.fatal()) {
                    state.set(ChallengePhase3State.FAILED);
                }
                logger.log(
                        Level.SEVERE,
                        "Challenge persistence operation failed ["
                                + exception.failureCode() + "].",
                        exception);
                fail(future, new IllegalStateException(
                        "Challenge persistence failed ["
                                + exception.failureCode() + "].",
                        exception));
            } catch (RuntimeException exception) {
                state.set(ChallengePhase3State.FAILED);
                logger.log(
                        Level.SEVERE,
                        "Challenge persistence encountered invalid state.",
                        exception);
                fail(future, new IllegalStateException(
                        "Challenge persistence failed closed.",
                        exception));
            } finally {
                activeOperationFuture.compareAndSet(future, null);
                completedOperations.incrementAndGet();
            }
        }

        @Override
        public void rejectForShutdown() {
            if (claimed.compareAndSet(false, true)) {
                fail(future, new IllegalStateException(
                        "Challenge persistence closed before queued operation execution "
                                + "[SERVICE_CLOSING]."));
                completedOperations.incrementAndGet();
            }
        }
    }

    private interface ShutdownRejectable {
        void rejectForShutdown();
    }

    @FunctionalInterface
    private interface StoreOperation<T> {
        T run() throws ChallengeStoreException;
    }
}
