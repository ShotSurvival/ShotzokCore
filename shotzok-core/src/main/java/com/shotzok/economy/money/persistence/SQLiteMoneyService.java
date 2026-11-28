package com.shotzok.economy.money.persistence;

import com.shotzok.bounty.BountyAggregateSnapshot;
import com.shotzok.bounty.BountyPayoutResult;
import com.shotzok.bounty.BountyPersistenceService;
import com.shotzok.bounty.BountyPlacementResult;
import com.shotzok.bounty.BountyReconciliationReport;
import com.shotzok.bounty.BountyStorageStatus;
import com.shotzok.economy.auction.AuctionDeliverySnapshot;
import com.shotzok.economy.auction.AuctionIntegrityReport;
import com.shotzok.economy.auction.AuctionListingSnapshot;
import com.shotzok.economy.auction.AuctionListingState;
import com.shotzok.economy.auction.AuctionPersistenceService;
import com.shotzok.economy.auction.AuctionPreparedListing;
import com.shotzok.economy.auction.AuctionPurchaseRequest;
import com.shotzok.economy.auction.AuctionPageRequest;
import com.shotzok.economy.auction.AuctionStorageResult;
import com.shotzok.economy.auction.AuctionStorageStatus;
import com.shotzok.economy.auction.AuctionSellerNotificationSnapshot;
import com.shotzok.economy.money.LedgerDirection;
import com.shotzok.economy.money.LedgerPosting;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.MoneyBalanceResult;
import com.shotzok.economy.money.MoneyBalanceStatus;
import com.shotzok.economy.money.MoneyIntegrityReport;
import com.shotzok.economy.money.MoneyIntegrityStatus;
import com.shotzok.economy.money.MoneyLeaderboardResult;
import com.shotzok.economy.money.MoneyMetadata;
import com.shotzok.economy.money.MoneyOperationType;
import com.shotzok.economy.money.MoneyService;
import com.shotzok.economy.money.MoneyServiceState;
import com.shotzok.economy.money.MoneyShutdownReport;
import com.shotzok.economy.money.MoneyStartupResult;
import com.shotzok.economy.money.MoneySystemAccount;
import com.shotzok.economy.money.MoneyTransactionReason;
import com.shotzok.economy.money.MoneyTransactionRequest;
import com.shotzok.economy.money.MoneyTransactionResult;
import com.shotzok.economy.money.MoneyTransactionStatus;
import com.shotzok.economy.money.PlayerMoneyAccount;
import com.shotzok.economy.money.config.MoneyConfig;
import com.shotzok.economy.money.routing.MoneyRoutingGate;
import com.shotzok.economy.operations.AuctionOperatorModels;
import com.shotzok.economy.operations.AuctionOperatorService;
import com.shotzok.economy.operations.MoneyAccountSnapshot;
import com.shotzok.economy.operations.MoneyAdminAdjustment;
import com.shotzok.economy.operations.MoneyHistoryPage;
import com.shotzok.economy.operations.MoneyOperatorHealth;
import com.shotzok.economy.operations.MoneyOperatorService;
import com.shotzok.economy.sell.CompletedSellOutboxEvent;
import com.shotzok.economy.sell.CompletedSellReceipt;
import com.shotzok.economy.sell.CompletedSellStreamHead;
import com.shotzok.economy.sell.NativeSellSessionResult;
import com.shotzok.economy.sell.NativeSellSessionSnapshot;
import com.shotzok.economy.sell.NativeSellSessionState;
import com.shotzok.economy.sell.SellPersistenceService;
import com.shotzok.economy.sell.SellPreparedSale;
import com.shotzok.economy.sell.SellSagaSnapshot;
import com.shotzok.economy.sell.SellSagaState;
import com.shotzok.economy.sell.SellStorageResult;
import com.shotzok.economy.sell.SellStorageStatus;
import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import java.util.logging.Logger;

public final class SQLiteMoneyService
        implements MoneyService, SellPersistenceService, AuctionPersistenceService,
        BountyPersistenceService, MoneyOperatorService, AuctionOperatorService,
        com.shotzok.economy.bank.BankPersistenceService,
        com.shotzok.economy.money.MoneyAnalyticsService {
    private final Object lifecycleLock = new Object();
    private final MoneyConfig config;
    private final MoneyRoutingGate routingGate;
    private final Logger logger;
    private final Clock clock;
    private final ThreadPoolExecutor executor;
    private final ExecutorService completionExecutor;
    private final AtomicReference<MoneyServiceState> state =
            new AtomicReference<>(MoneyServiceState.NEW);
    private final AtomicLong acceptedOperations = new AtomicLong();
    private final AtomicLong completedOperations = new AtomicLong();
    private final AtomicLong rejectedOperations = new AtomicLong();
    private final AtomicBoolean forcedShutdown = new AtomicBoolean();
    private final AtomicLong verifiedBackupCount = new AtomicLong();
    private final CompletableFuture<MoneyStartupResult> startupFuture = new CompletableFuture<>();
    private final SqliteMoneyStore store;
    private boolean closeQueued;

    public SQLiteMoneyService(
            Path shotzokCoreDataFolder,
            MoneyConfig config,
            MoneyRoutingGate routingGate,
            Logger logger
    ) {
        this(
                shotzokCoreDataFolder,
                config,
                routingGate,
                logger,
                Clock.systemUTC(),
                MoneyStoreFaultInjector.NONE);
    }

    SQLiteMoneyService(
            Path shotzokCoreDataFolder,
            MoneyConfig config,
            MoneyRoutingGate routingGate,
            Logger logger,
            Clock clock,
            MoneyStoreFaultInjector faultInjector
    ) {
        Path dataRoot = shotzokCoreDataFolder.toAbsolutePath().normalize();
        this.config = Objects.requireNonNull(config, "config");
        this.routingGate = Objects.requireNonNull(routingGate, "routingGate");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.completionExecutor = Executors.newThreadPerTaskExecutor(
                Thread.ofVirtual().name("shotzok-money-result-", 0L).factory());
        this.store = new SqliteMoneyStore(
                dataRoot,
                dataRoot.resolve("data").resolve("economy").resolve("money.db"),
                dataRoot.resolve("backups").resolve("economy"),
                config,
                routingGate,
                new MoneyCommitGate(),
                logger,
                clock,
                faultInjector);
        this.executor = new ThreadPoolExecutor(
                1,
                1,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(config.queueCapacity() + 1),
                runnable -> {
                    Thread thread = new Thread(runnable, "shotzok-money-db");
                    thread.setDaemon(true);
                    thread.setUncaughtExceptionHandler((failedThread, throwable) ->
                            logger.log(Level.SEVERE, "Uncaught failure on the Money database worker.", throwable));
                    return thread;
                },
                new ThreadPoolExecutor.AbortPolicy()) {
            @Override
            protected void terminated() {
                try {
                    closeStoreAfterTermination();
                } finally {
                    completionExecutor.shutdown();
                    super.terminated();
                }
            }
        };
    }

    public CompletableFuture<MoneyStartupResult> start() {
        synchronized (lifecycleLock) {
            if (!state.compareAndSet(MoneyServiceState.NEW, MoneyServiceState.STARTING)) {
                MoneyServiceState current = state.get();
                if (current != MoneyServiceState.STARTING && !startupFuture.isDone()) {
                    deliver(startupFuture, new MoneyStartupResult(
                            current,
                            store.lastIntegrityReport(),
                            "SERVICE_" + current.name(),
                            "Money startup is unavailable after lifecycle state " + current + "."));
                }
                return startupFuture;
            }
            executor.execute(() -> {
                try {
                    MoneyIntegrityReport integrity = store.open();
                    verifiedBackupCount.set(store.verifiedBackupCount());
                    long startupPermit = routingGate.capturePermit();
                    if (startupPermit >= 0L) {
                        boolean[] published = {false};
                        boolean permitRan = routingGate.runIfPermitValid(
                                startupPermit,
                                () -> {
                                    published[0] = state.compareAndSet(
                                            MoneyServiceState.STARTING,
                                            MoneyServiceState.READY);
                                });
                        if (permitRan && published[0]) {
                            deliver(startupFuture, new MoneyStartupResult(
                                    MoneyServiceState.READY,
                                    integrity,
                                    "",
                                    "Money storage initialized and routing is exclusive."));
                            return;
                        }
                    }

                    MoneyServiceState readyState = MoneyServiceState.ROUTING_CONFLICT;
                    boolean transitioned = state.compareAndSet(
                            MoneyServiceState.STARTING,
                            readyState);
                    if (!transitioned) {
                        MoneyServiceState interruptedState = state.get();
                        deliver(startupFuture, new MoneyStartupResult(
                                interruptedState,
                                integrity,
                                "STARTUP_INTERRUPTED",
                                "Money storage initialized while the service was already closing."));
                        return;
                    }
                    deliver(startupFuture, new MoneyStartupResult(
                            readyState,
                            integrity,
                            "ROUTING_CONFLICT",
                            "Money storage initialized, but an external Money route is active."));
                } catch (MoneyStoreException exception) {
                    state.set(MoneyServiceState.FAILED);
                    deliver(startupFuture, new MoneyStartupResult(
                            MoneyServiceState.FAILED,
                            store.lastIntegrityReport(),
                            "STORAGE_INTEGRITY_FAILURE",
                            safeMessage(exception)));
                } catch (Throwable throwable) {
                    if (throwable instanceof Error fatal
                            && !(fatal instanceof LinkageError)
                            && !(fatal instanceof AssertionError)) {
                        throw fatal;
                    }
                    state.set(MoneyServiceState.FAILED);
                    logger.log(
                            Level.SEVERE,
                            "Unexpected Money startup failure; storage remains unavailable.",
                            throwable);
                    deliver(startupFuture, new MoneyStartupResult(
                            MoneyServiceState.FAILED,
                            store.lastIntegrityReport(),
                            "UNEXPECTED_STARTUP_FAILURE",
                            safeMessage(throwable)));
                }
            });
        }
        return startupFuture;
    }

    public void routingChanged() {
        if (!routingGate.report().safe()) {
            state.compareAndSet(MoneyServiceState.READY, MoneyServiceState.ROUTING_CONFLICT);
        }
    }

    @Override
    public CompletableFuture<MoneyBalanceResult> balance(UUID playerId) {
        Objects.requireNonNull(playerId, "playerId");
        long permit = routingGate.capturePermit();
        if (permit < 0L) {
            return CompletableFuture.completedFuture(new MoneyBalanceResult(
                    playerId,
                    MoneyBalanceStatus.ROUTING_CONFLICT,
                    Optional.empty(),
                    "ROUTING_CONFLICT"));
        }
        CompletableFuture<MoneyBalanceResult> future = new CompletableFuture<>();
        if (!admit(
                () -> {
                    if (!routingGate.permitStillValid(permit)) {
                        deliver(future, new MoneyBalanceResult(
                                playerId,
                                MoneyBalanceStatus.ROUTING_CONFLICT,
                                Optional.empty(),
                                "ROUTING_CONFLICT"));
                        return;
                    }
                    try {
                        MoneyBalanceResult result = store.balance(playerId);
                        boolean exposed = routingGate.runIfPermitValid(
                                permit,
                                () -> {
                                });
                        deliver(future, exposed
                                ? result
                                : new MoneyBalanceResult(
                                        playerId,
                                        MoneyBalanceStatus.ROUTING_CONFLICT,
                                        Optional.empty(),
                                        "ROUTING_CONFLICT"));
                    } catch (MoneyStoreException exception) {
                        handleStoreFailure(exception);
                        deliver(future, unavailableBalance(playerId, "STORAGE_FAILURE"));
                    }
                },
                () -> deliver(future, unavailableBalance(playerId, admissionFailureCode())))) {
            return future;
        }
        return future;
    }

    @Override
    public CompletableFuture<MoneyLeaderboardResult> topPlayerBalances(int limit) {
        if (limit < 1 || limit > 500) {
            throw new IllegalArgumentException("Money leaderboard limit must be 1..500.");
        }
        long permit = routingGate.capturePermit();
        if (permit < 0L) {
            return CompletableFuture.completedFuture(new MoneyLeaderboardResult(
                    MoneyBalanceStatus.ROUTING_CONFLICT, List.of(), "ROUTING_CONFLICT"));
        }
        CompletableFuture<MoneyLeaderboardResult> future = new CompletableFuture<>();
        admit(() -> {
            if (!routingGate.permitStillValid(permit)) {
                deliver(future, new MoneyLeaderboardResult(
                        MoneyBalanceStatus.ROUTING_CONFLICT, List.of(), "ROUTING_CONFLICT"));
                return;
            }
            try {
                List<com.shotzok.economy.money.MoneyPlayerBalance> rows =
                        store.topPlayerBalances(limit);
                if (!routingGate.permitStillValid(permit)) {
                    deliver(future, new MoneyLeaderboardResult(
                            MoneyBalanceStatus.ROUTING_CONFLICT, List.of(), "ROUTING_CONFLICT"));
                    return;
                }
                deliver(future, new MoneyLeaderboardResult(
                        MoneyBalanceStatus.AVAILABLE, rows, ""));
            } catch (MoneyStoreException exception) {
                handleStoreFailure(exception);
                deliver(future, unavailableLeaderboard("STORAGE_FAILURE"));
            }
        }, () -> deliver(future, unavailableLeaderboard(admissionFailureCode())));
        return future;
    }

    @Override
    public CompletableFuture<MoneyTransactionResult> credit(
            UUID transactionId,
            UUID playerId,
            MoneySystemAccount source,
            MoneyAmount amount,
            MoneyTransactionReason reason,
            MoneyMetadata metadata
    ) {
        return submit(new MoneyTransactionRequest(
                transactionId,
                MoneyOperationType.CREDIT_FROM_SYSTEM,
                reason,
                List.of(
                        new LedgerPosting(source, LedgerDirection.DEBIT, amount),
                        new LedgerPosting(new PlayerMoneyAccount(playerId), LedgerDirection.CREDIT, amount)),
                metadata));
    }

    @Override
    public CompletableFuture<MoneyTransactionResult> debit(
            UUID transactionId,
            UUID playerId,
            MoneySystemAccount sink,
            MoneyAmount amount,
            MoneyTransactionReason reason,
            MoneyMetadata metadata
    ) {
        return submit(new MoneyTransactionRequest(
                transactionId,
                MoneyOperationType.DEBIT_TO_SYSTEM,
                reason,
                List.of(
                        new LedgerPosting(new PlayerMoneyAccount(playerId), LedgerDirection.DEBIT, amount),
                        new LedgerPosting(sink, LedgerDirection.CREDIT, amount)),
                metadata));
    }

    @Override
    public CompletableFuture<MoneyTransactionResult> transfer(
            UUID transactionId,
            UUID fromPlayerId,
            UUID toPlayerId,
            MoneyAmount amount,
            MoneyMetadata metadata
    ) {
        return submit(new MoneyTransactionRequest(
                transactionId,
                MoneyOperationType.PLAYER_TRANSFER,
                MoneyTransactionReason.PLAYER_TRANSFER,
                List.of(
                        new LedgerPosting(
                                new PlayerMoneyAccount(fromPlayerId),
                                LedgerDirection.DEBIT,
                                amount),
                        new LedgerPosting(
                                new PlayerMoneyAccount(toPlayerId),
                                LedgerDirection.CREDIT,
                                amount)),
                metadata));
    }

    @Override
    public CompletableFuture<MoneyTransactionResult> applyBalanced(
            UUID transactionId,
            MoneyTransactionReason reason,
            List<LedgerPosting> postings,
            MoneyMetadata metadata
    ) {
        return submit(new MoneyTransactionRequest(
                transactionId,
                MoneyOperationType.BALANCED_POSTING,
                reason,
                postings,
                metadata));
    }

    @Override
    public CompletableFuture<NativeSellSessionResult> openNativeSession(
            UUID sessionId,
            UUID playerId,
            byte[] baselineBytes,
            byte[] baselineSha256
    ) {
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(playerId, "playerId");
        byte[] bytes = Objects.requireNonNull(baselineBytes, "baselineBytes").clone();
        byte[] hash = Objects.requireNonNull(baselineSha256, "baselineSha256").clone();
        return submitNativeSellMutation(
                sessionId,
                permit -> store.openNativeSellSession(
                        sessionId, playerId, bytes, hash, permit));
    }

    @Override
    public CompletableFuture<SellStorageResult> prepareNative(
            SellPreparedSale sale,
            UUID sessionId,
            byte[] postInventoryBytes,
            byte[] postInventorySha256
    ) {
        Objects.requireNonNull(sale, "sale");
        Objects.requireNonNull(sessionId, "sessionId");
        byte[] bytes = Objects.requireNonNull(
                postInventoryBytes, "postInventoryBytes").clone();
        byte[] hash = Objects.requireNonNull(
                postInventorySha256, "postInventorySha256").clone();
        return submitSellMutation(
                sale.saleId(),
                permit -> store.prepareNativeSell(
                        sale, sessionId, bytes, hash, permit));
    }

    @Override
    public CompletableFuture<NativeSellSessionResult> transitionNativeSession(
            UUID sessionId,
            NativeSellSessionState expected,
            NativeSellSessionState target,
            String failureCode
    ) {
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(expected, "expected");
        Objects.requireNonNull(target, "target");
        String safeFailure = failureCode == null ? "" : failureCode;
        if (safeFailure.length() > 96
                || (!safeFailure.isEmpty() && !safeFailure.matches("[A-Z0-9_]+"))) {
            throw new IllegalArgumentException("Native sell failure code is invalid.");
        }
        return submitNativeSellMutation(
                sessionId,
                permit -> store.transitionNativeSellSession(
                        sessionId, expected, target, safeFailure, permit));
    }

    @Override
    public CompletableFuture<Optional<NativeSellSessionSnapshot>> activeNativeSession(
            UUID playerId
    ) {
        Objects.requireNonNull(playerId, "playerId");
        return submitSellRead(() -> store.activeNativeSellSession(playerId));
    }

    @Override
    public CompletableFuture<Optional<NativeSellSessionSnapshot>> nativeSessionForSale(
            UUID saleId
    ) {
        Objects.requireNonNull(saleId, "saleId");
        return submitSellRead(() -> store.nativeSellSessionForSale(saleId));
    }

    @Override
    public CompletableFuture<SellStorageResult> prepare(SellPreparedSale sale) {
        Objects.requireNonNull(sale, "sale");
        return submitSellMutation(
                sale.saleId(),
                permit -> store.prepareSell(sale, permit));
    }

    @Override
    public CompletableFuture<SellStorageResult> prepareChest(SellPreparedSale sale, byte[] source) {
        byte[] copy = source.clone();
        if (copy.length == 0 || copy.length > 16 * 1_048_576) {
            throw new IllegalArgumentException("Chest journal exceeds its bound.");
        }
        return submitSellMutation(sale.saleId(), permit -> store.prepareChestSell(sale, copy, permit));
    }

    @Override
    public CompletableFuture<java.util.Map<UUID, byte[]>> pendingChestSales() {
        return submitSellRead(() -> store.pendingChestSales());
    }

    @Override
    public CompletableFuture<SellStorageResult> releaseChest(UUID saleId) {
        return submitSellMutation(saleId, permit -> store.releaseChestSell(saleId, permit));
    }

    @Override
    public CompletableFuture<SellStorageResult> transition(
            UUID saleId,
            SellSagaState expected,
            SellSagaState target,
            byte[] proofSha256,
            String failureCode
    ) {
        Objects.requireNonNull(saleId, "saleId");
        Objects.requireNonNull(expected, "expected");
        Objects.requireNonNull(target, "target");
        byte[] proof = proofSha256 == null ? null : proofSha256.clone();
        if (proof != null && proof.length != 32) {
            throw new IllegalArgumentException("Sell transition proof must be SHA-256.");
        }
        String safeFailure = failureCode == null ? "" : failureCode;
        if (safeFailure.length() > 96
                || (!safeFailure.isEmpty() && !safeFailure.matches("[A-Z0-9_]+"))) {
            throw new IllegalArgumentException("Sell transition failure code is invalid.");
        }
        return submitSellMutation(
                saleId,
                permit -> store.transitionSell(
                        saleId,
                        expected,
                        target,
                        proof,
                        safeFailure,
                        permit));
    }

    @Override
    public CompletableFuture<SellStorageResult> settleEscrowed(UUID saleId) {
        Objects.requireNonNull(saleId, "saleId");
        return submitSellMutation(
                saleId,
                permit -> store.settleEscrowedSell(saleId, permit));
    }

    @Override
    public CompletableFuture<Optional<SellSagaSnapshot>> activeSale(UUID playerId) {
        Objects.requireNonNull(playerId, "playerId");
        return submitSellRead(() -> store.activeSell(playerId));
    }

    @Override
    public CompletableFuture<Optional<SellSagaSnapshot>> sale(UUID saleId) {
        Objects.requireNonNull(saleId, "saleId");
        return submitSellRead(() -> store.sellById(saleId));
    }

    @Override
    public CompletableFuture<List<SellSagaSnapshot>> recoverableSales(int limit) {
        if (limit < 1 || limit > 1000) {
            throw new IllegalArgumentException("Sell recovery limit must be between 1 and 1000.");
        }
        return submitSellRead(() -> store.recoverableSells(limit));
    }

    @Override
    public CompletableFuture<AuctionStorageResult> prepare(
            AuctionPreparedListing listing,
            int maximumActiveListings
    ) {
        Objects.requireNonNull(listing, "listing");
        if (maximumActiveListings < 1 || maximumActiveListings > 10_000) {
            throw new IllegalArgumentException("Invalid active auction listing limit.");
        }
        return submitAuctionMutation(
                listing.listingId(),
                permit -> store.prepareAuction(
                        listing,
                        maximumActiveListings,
                        permit));
    }

    @Override
    public CompletableFuture<AuctionStorageResult> activate(
            UUID listingId,
            byte[] escrowProofSha256
    ) {
        Objects.requireNonNull(listingId, "listingId");
        byte[] proof = Objects.requireNonNull(
                escrowProofSha256,
                "escrowProofSha256").clone();
        if (proof.length != 32) {
            throw new IllegalArgumentException("Auction escrow proof must be SHA-256.");
        }
        return submitAuctionMutation(
                listingId,
                permit -> store.activateAuction(listingId, proof, permit));
    }

    @Override
    public CompletableFuture<AuctionStorageResult> abortPreparation(
            UUID listingId,
            UUID sellerId,
            byte[] retainedItemProofSha256
    ) {
        Objects.requireNonNull(listingId, "listingId");
        Objects.requireNonNull(sellerId, "sellerId");
        byte[] proof = Objects.requireNonNull(
                retainedItemProofSha256,
                "retainedItemProofSha256").clone();
        if (proof.length != 32) {
            throw new IllegalArgumentException("Auction retained-item proof must be SHA-256.");
        }
        return submitAuctionMutation(
                listingId,
                permit -> store.abortAuctionPreparation(
                        listingId,
                        sellerId,
                        proof,
                        permit));
    }

    @Override
    public CompletableFuture<AuctionStorageResult> purchase(
            AuctionPurchaseRequest request
    ) {
        Objects.requireNonNull(request, "request");
        return submitAuctionMutation(
                request.listingId(),
                permit -> store.purchaseAuction(request, permit));
    }

    @Override
    public CompletableFuture<AuctionStorageResult> cancel(
            UUID listingId,
            int expectedRevision,
            UUID sellerId
    ) {
        Objects.requireNonNull(listingId, "listingId");
        Objects.requireNonNull(sellerId, "sellerId");
        if (expectedRevision < 0) {
            throw new IllegalArgumentException("Auction revision cannot be negative.");
        }
        return submitAuctionMutation(
                listingId,
                permit -> store.cancelAuction(
                        listingId,
                        expectedRevision,
                        sellerId,
                        permit));
    }

    @Override
    public CompletableFuture<List<AuctionStorageResult>> expire(
            Instant cutoff,
            int limit
    ) {
        Objects.requireNonNull(cutoff, "cutoff");
        validateAuctionLimit(limit, 1000);
        return submitAuctionMutationList(
                permit -> store.expireAuctions(cutoff, limit, permit));
    }

    @Override
    public CompletableFuture<Optional<AuctionListingSnapshot>> listing(
            UUID listingId
    ) {
        Objects.requireNonNull(listingId, "listingId");
        return submitAuctionRead(() -> store.auctionListing(listingId));
    }

    @Override
    public CompletableFuture<List<AuctionListingSnapshot>> listingsById(
            List<UUID> listingIds
    ) {
        Objects.requireNonNull(listingIds, "listingIds");
        if (listingIds.size() > 45 || listingIds.stream().anyMatch(Objects::isNull)
                || new java.util.HashSet<>(listingIds).size() != listingIds.size()) {
            throw new IllegalArgumentException(
                    "Auction listing batch must contain at most 45 unique IDs.");
        }
        List<UUID> immutable = List.copyOf(listingIds);
        return submitAuctionRead(() -> store.auctionListingsById(immutable));
    }

    @Override
    public CompletableFuture<List<AuctionListingSnapshot>> activeListings(
            AuctionPageRequest request
    ) {
        Objects.requireNonNull(request, "request");
        return submitAuctionRead(() -> store.activeAuctionListings(request));
    }

    @Override
    public CompletableFuture<List<AuctionListingSnapshot>> listings(
            UUID sellerId,
            AuctionListingState state,
            long afterSequence,
            int limit
    ) {
        Objects.requireNonNull(sellerId, "sellerId");
        Objects.requireNonNull(state, "state");
        if (afterSequence < 0L) {
            throw new IllegalArgumentException("Auction cursor cannot be negative.");
        }
        validateAuctionLimit(limit, 100);
        return submitAuctionRead(
                () -> store.auctionListings(
                        sellerId,
                        state,
                        afterSequence,
                        limit));
    }

    @Override
    public CompletableFuture<List<AuctionDeliverySnapshot>> claims(
            UUID ownerId,
            int limit
    ) {
        Objects.requireNonNull(ownerId, "ownerId");
        validateAuctionLimit(limit, 100);
        return submitAuctionRead(() -> store.auctionClaims(ownerId, limit));
    }

    @Override
    public CompletableFuture<Optional<AuctionDeliverySnapshot>> delivery(UUID deliveryId, UUID ownerId) {
        Objects.requireNonNull(deliveryId, "deliveryId");
        Objects.requireNonNull(ownerId, "ownerId");
        return submitAuctionRead(() -> store.auctionDelivery(deliveryId, ownerId));
    }

    @Override
    public CompletableFuture<List<AuctionSellerNotificationSnapshot>> notifications(
            UUID sellerId,
            int limit
    ) {
        Objects.requireNonNull(sellerId, "sellerId");
        validateAuctionLimit(limit, 100);
        return submitAuctionRead(() -> store.auctionNotifications(sellerId, limit));
    }

    @Override
    public CompletableFuture<AuctionStorageResult> acknowledgeNotification(
            UUID notificationId,
            UUID sellerId
    ) {
        Objects.requireNonNull(notificationId, "notificationId");
        Objects.requireNonNull(sellerId, "sellerId");
        return submitAuctionMutation(
                notificationId,
                permit -> store.acknowledgeAuctionNotification(
                        notificationId, sellerId, permit));
    }

    @Override
    public CompletableFuture<AuctionStorageResult> leaseDelivery(
            UUID deliveryId,
            UUID ownerId,
            UUID leaseToken
    ) {
        Objects.requireNonNull(deliveryId, "deliveryId");
        Objects.requireNonNull(ownerId, "ownerId");
        Objects.requireNonNull(leaseToken, "leaseToken");
        return submitAuctionMutation(
                deliveryId,
                permit -> store.leaseAuctionDelivery(
                        deliveryId,
                        ownerId,
                        leaseToken,
                        permit));
    }

    @Override
    public CompletableFuture<AuctionStorageResult> completeDelivery(
            UUID deliveryId,
            UUID ownerId,
            UUID leaseToken,
            byte[] durabilityProofSha256
    ) {
        Objects.requireNonNull(deliveryId, "deliveryId");
        Objects.requireNonNull(ownerId, "ownerId");
        Objects.requireNonNull(leaseToken, "leaseToken");
        byte[] proof = Objects.requireNonNull(
                durabilityProofSha256,
                "durabilityProofSha256").clone();
        if (proof.length != 32) {
            throw new IllegalArgumentException("Auction delivery proof must be SHA-256.");
        }
        return submitAuctionMutation(
                deliveryId,
                permit -> store.completeAuctionDelivery(
                        deliveryId,
                        ownerId,
                        leaseToken,
                        proof,
                        permit));
    }

    @Override
    public CompletableFuture<AuctionIntegrityReport> auctionIntegrityReport() {
        return submitAuctionRead(store::auctionReconciliationReport);
    }

    @Override
    public CompletableFuture<List<CompletedSellReceipt>> receipts(
            UUID playerId,
            long afterSequence,
            int limit
    ) {
        Objects.requireNonNull(playerId, "playerId");
        validateSellPage(afterSequence, limit);
        return submitSellRead(() -> store.sellReceipts(playerId, afterSequence, limit));
    }

    @Override
    public CompletableFuture<Optional<CompletedSellReceipt>> receipt(UUID saleId) {
        Objects.requireNonNull(saleId, "saleId");
        return submitSellRead(() -> store.sellReceipt(saleId));
    }

    @Override
    public CompletableFuture<List<CompletedSellReceipt>> recentReceipts(
            UUID playerId,
            long beforeSequence,
            int limit
    ) {
        Objects.requireNonNull(playerId, "playerId");
        validateSellPage(beforeSequence, limit);
        return submitSellRead(() ->
                store.recentSellReceipts(playerId, beforeSequence, limit));
    }

    @Override
    public CompletableFuture<List<CompletedSellOutboxEvent>> replayCompleted(
            long afterSequence,
            int limit
    ) {
        validateSellPage(afterSequence, limit);
        return submitSellRead(() -> store.completedSellOutbox(afterSequence, limit));
    }

    @Override
    public CompletableFuture<CompletedSellStreamHead> completedStreamHead() {
        return submitSellRead(store::completedSellStreamHead);
    }

    @Override
    public CompletableFuture<MoneyIntegrityReport> reconciliationReport() {
        MoneyServiceState current = state.get();
        if (current != MoneyServiceState.READY
                && current != MoneyServiceState.ROUTING_CONFLICT) {
            return CompletableFuture.completedFuture(unavailableIntegrity("SERVICE_" + current.name()));
        }
        CompletableFuture<MoneyIntegrityReport> future = new CompletableFuture<>();
        admitReconciliation(
                () -> {
                    try {
                        MoneyIntegrityReport report = store.reconciliationReport();
                        if (!report.healthy()) {
                            state.set(MoneyServiceState.FAILED);
                        }
                        deliver(future, report);
                    } catch (MoneyStoreException exception) {
                        handleStoreFailure(exception);
                        deliver(future, unavailableIntegrity(
                                "STORAGE_FAILURE: " + safeMessage(exception)));
                    }
                },
                () -> deliver(future, unavailableIntegrity(admissionFailureCode())));
        return future;
    }

    /** Staff analytics: read-only, queued on this service's worker like any operator read. */
    @Override
    public CompletableFuture<Long> playerMoneySupplyCents() {
        return submitOperatorRead(store::playerMoneySupplyCents);
    }

    @Override
    public CompletableFuture<com.shotzok.economy.money.MoneyEconomyInsights> insights(
            Instant from, Instant to, Instant previousFrom, Instant previousTo) {
        if (from.isBefore(Instant.EPOCH) || to.isBefore(from) || previousFrom.isBefore(Instant.EPOCH)
                || previousTo.isBefore(previousFrom)) throw new IllegalArgumentException("Invalid analytics window");
        return submitOperatorRead(() -> store.insights(from.toEpochMilli(), to.toEpochMilli(),
                previousFrom.toEpochMilli(), previousTo.toEpochMilli(), clock.instant()));
    }

    /** Staff analytics: read-only, queued on this service's worker like any operator read. */
    @Override
    public CompletableFuture<com.shotzok.economy.money.MoneyActivity> activity(
            Instant from, Instant to, int topSellers) {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        long fromMs = Math.max(0L, from.toEpochMilli());
        long toMs = Math.max(fromMs, to.toEpochMilli());
        int limit = Math.max(0, Math.min(10, topSellers));
        return submitOperatorRead(() -> store.activity(fromMs, toMs, limit));
    }

    @Override
    public CompletableFuture<MoneyAccountSnapshot> account(UUID playerId) {
        Objects.requireNonNull(playerId, "playerId");
        return submitOperatorRead(() -> store.accountSnapshot(playerId));
    }

    @Override
    public CompletableFuture<MoneyHistoryPage> moneyHistory(
            UUID playerId, int page, int pageSize
    ) {
        Objects.requireNonNull(playerId, "playerId");
        validateOperatorPage(page, pageSize);
        return submitOperatorRead(() -> store.history(playerId, page, pageSize));
    }

    @Override
    public CompletableFuture<MoneyTransactionResult> adjust(
            MoneyAdminAdjustment adjustment
    ) {
        return adjustOutcome(adjustment, false).thenApply(AdjustmentOutcome::result);
    }

    @Override
    public CompletableFuture<AdjustmentOutcome> adjustAndReadBalance(
            MoneyAdminAdjustment adjustment
    ) {
        return adjustOutcome(adjustment, true);
    }

    /**
     * With {@code readBalance}, an applied adjustment also reads the player's stored balance
     * in the same worker task, before any later operation can run.
     */
    private CompletableFuture<AdjustmentOutcome> adjustOutcome(
            MoneyAdminAdjustment adjustment,
            boolean readBalance
    ) {
        Objects.requireNonNull(adjustment, "adjustment");
        long permit = routingGate.capturePermit();
        if (permit < 0L) {
            return CompletableFuture.completedFuture(new AdjustmentOutcome(unavailableTransaction(
                    adjustment.operationId(),
                    MoneyTransactionStatus.ROUTING_CONFLICT,
                    "ROUTING_CONFLICT"), Optional.empty()));
        }
        if (adjustment.operation() == MoneyAdminAdjustment.Operation.SET
                && adjustment.ledgerDelta().isZero()) {
            MoneyAccountSnapshot expected = adjustment.expectedSnapshot().orElseThrow();
            return submitOperatorRead(() -> {
                if (!routingGate.permitStillValid(permit)) {
                    return new AdjustmentOutcome(unavailableTransaction(
                            adjustment.operationId(),
                            MoneyTransactionStatus.ROUTING_CONFLICT,
                            "ROUTING_CONFLICT"), Optional.empty());
                }
                MoneyAccountSnapshot current = store.accountSnapshot(adjustment.targetPlayerId());
                MoneyTransactionStatus status = current.balance().equals(expected.balance())
                        && current.revision() == expected.revision()
                        ? MoneyTransactionStatus.ALREADY_APPLIED
                        : MoneyTransactionStatus.STALE_BALANCE;
                return new AdjustmentOutcome(new MoneyTransactionResult(
                        adjustment.operationId(),
                        status,
                        status,
                        Instant.ofEpochMilli(Math.max(0L, clock.millis())),
                        status == MoneyTransactionStatus.ALREADY_APPLIED
                                ? "NO_CHANGE" : "STALE_BALANCE"),
                        status == MoneyTransactionStatus.ALREADY_APPLIED
                                ? Optional.of(current.balance()) : Optional.empty());
            });
        }
        MoneyTransactionRequest request = adjustmentRequest(adjustment);
        CompletableFuture<AdjustmentOutcome> future = new CompletableFuture<>();
        admit(
                () -> {
                    if (!routingGate.permitStillValid(permit)) {
                        deliver(future, new AdjustmentOutcome(unavailableTransaction(
                                adjustment.operationId(),
                                MoneyTransactionStatus.ROUTING_CONFLICT,
                                "ROUTING_CONFLICT"), Optional.empty()));
                        return;
                    }
                    try {
                        MoneyTransactionResult result = adjustment.expectedSnapshot().isPresent()
                                ? store.applyCompared(
                                        request,
                                        adjustment.expectedSnapshot().orElseThrow(),
                                        permit)
                                : store.apply(request, permit);
                        MoneyTransactionResult outcome;
                        if (forcedShutdown.get()) {
                            outcome = unavailableTransaction(
                                        adjustment.operationId(),
                                        MoneyTransactionStatus.COMMIT_OUTCOME_UNKNOWN,
                                        "FORCED_SHUTDOWN_OUTCOME_UNKNOWN");
                        } else if (result.status() == MoneyTransactionStatus.ROUTING_CONFLICT) {
                            outcome = result;
                        } else {
                            boolean exposed = routingGate.runIfPermitValid(permit, () -> {
                            });
                            outcome = exposed
                                    ? result
                                    : unavailableTransaction(
                                            adjustment.operationId(),
                                            MoneyTransactionStatus.ROUTING_CONFLICT,
                                            "ROUTING_CONFLICT_AFTER_COMMIT");
                        }
                        Optional<MoneyAmount> balanceAfter = Optional.empty();
                        if (readBalance && outcome.applied()) {
                            try {
                                balanceAfter = Optional.of(
                                        store.accountSnapshot(adjustment.targetPlayerId()).balance());
                            } catch (MoneyStoreException ignored) {
                                // The adjustment stands; staff are told to inspect the balance.
                            }
                        }
                        deliver(future, new AdjustmentOutcome(outcome, balanceAfter));
                    } catch (MoneyStoreException exception) {
                        handleStoreFailure(exception);
                        deliver(future, new AdjustmentOutcome(unavailableTransaction(
                                adjustment.operationId(),
                                "COMMIT_OUTCOME_UNKNOWN".equals(exception.failureCode())
                                        ? MoneyTransactionStatus.COMMIT_OUTCOME_UNKNOWN
                                        : MoneyTransactionStatus.STORAGE_UNAVAILABLE,
                                exception.failureCode()), Optional.empty()));
                    }
                },
                () -> deliver(future, new AdjustmentOutcome(unavailableTransaction(
                        adjustment.operationId(),
                        state.get() == MoneyServiceState.CLOSING
                                ? MoneyTransactionStatus.SERVICE_CLOSING
                                : MoneyTransactionStatus.STORAGE_UNAVAILABLE,
                        admissionFailureCode()), Optional.empty())));
        return future;
    }

    @Override
    public MoneyOperatorHealth health() {
        MoneyIntegrityReport integrity = store.lastIntegrityReport();
        return new MoneyOperatorHealth(
                state.get(),
                routingGate.report().status(),
                Math.min(executor.getQueue().size(), config.queueCapacity()),
                config.queueCapacity(),
                acceptedOperations.get(),
                completedOperations.get(),
                rejectedOperations.get(),
                integrity == null
                        ? MoneyIntegrityStatus.UNAVAILABLE : integrity.status(),
                integrity == null
                        ? Instant.EPOCH : integrity.checkedAt(),
                verifiedBackupCount.get());
    }

    @Override
    public CompletableFuture<Optional<AuctionOperatorModels.Inspection>> inspect(
            UUID listingId
    ) {
        Objects.requireNonNull(listingId, "listingId");
        return submitAuctionRead(() -> store.auctionOperatorInspection(listingId));
    }

    @Override
    public CompletableFuture<AuctionOperatorModels.HistoryPage> auctionHistory(
            UUID playerId, int page, int pageSize
    ) {
        Objects.requireNonNull(playerId, "playerId");
        validateOperatorPage(page, pageSize);
        return submitAuctionRead(() -> store.auctionOperatorHistory(
                playerId, page, pageSize));
    }

    @Override
    public CompletableFuture<List<AuctionOperatorModels.Inspection>> holds(
            int page, int pageSize
    ) {
        validateOperatorPage(page, pageSize);
        return submitAuctionRead(() -> store.auctionOperatorHolds(page, pageSize));
    }

    @Override
    public CompletableFuture<AuctionStorageResult> cancel(
            AuctionOperatorModels.AdminCancel request
    ) {
        Objects.requireNonNull(request, "request");
        return submitAuctionMutation(
                request.listingId(),
                permit -> store.adminCancelAuction(request, permit));
    }

    @Override
    public CompletableFuture<AuctionIntegrityReport> integrity() {
        return auctionIntegrityReport();
    }

    private MoneyTransactionRequest adjustmentRequest(MoneyAdminAdjustment adjustment) {
        LedgerDirection playerDirection;
        if (adjustment.operation() == MoneyAdminAdjustment.Operation.ADD) {
            playerDirection = LedgerDirection.CREDIT;
        } else if (adjustment.operation() == MoneyAdminAdjustment.Operation.REMOVE) {
            playerDirection = LedgerDirection.DEBIT;
        } else {
            MoneyAccountSnapshot expected = adjustment.expectedSnapshot().orElseThrow();
            playerDirection = adjustment.requestedAmount().compareTo(expected.balance()) >= 0
                    ? LedgerDirection.CREDIT : LedgerDirection.DEBIT;
        }
        LedgerDirection systemDirection = playerDirection == LedgerDirection.CREDIT
                ? LedgerDirection.DEBIT : LedgerDirection.CREDIT;
        return new MoneyTransactionRequest(
                adjustment.operationId(),
                MoneyOperationType.BALANCED_POSTING,
                MoneyTransactionReason.ADMIN_ADJUSTMENT,
                List.of(
                        new LedgerPosting(
                                MoneySystemAccount.ADMIN_ADJUSTMENTS,
                                systemDirection,
                                adjustment.ledgerDelta()),
                        new LedgerPosting(
                                new PlayerMoneyAccount(adjustment.targetPlayerId()),
                                playerDirection,
                                adjustment.ledgerDelta())),
                adjustment.metadata());
    }

    @Override
    public MoneyServiceState state() {
        return state.get();
    }

    public MoneyShutdownReport shutdown() {
        synchronized (lifecycleLock) {
            MoneyServiceState current = state.get();
            if (current == MoneyServiceState.CLOSED) {
                return shutdownReport(false, "");
            }
            if (current == MoneyServiceState.NEW) {
                state.set(MoneyServiceState.CLOSED);
                deliver(startupFuture, new MoneyStartupResult(
                        MoneyServiceState.CLOSED,
                        null,
                        "SERVICE_CLOSED",
                        "Money service was closed before startup."));
                executor.shutdownNow();
                return shutdownReport(false, "");
            }
            if (!closeQueued) {
                if (current != MoneyServiceState.FAILED) {
                    state.set(MoneyServiceState.CLOSING);
                }
                try {
                    executor.execute(new CloseTask());
                    closeQueued = true;
                } catch (RejectedExecutionException exception) {
                    state.set(MoneyServiceState.FAILED);
                }
                executor.shutdown();
            }
        }

        boolean terminated;
        try {
            terminated = executor.awaitTermination(
                    config.shutdownTimeoutMillis(),
                    TimeUnit.MILLISECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            terminated = false;
        }
        if (!terminated) {
            forcedShutdown.set(true);
            boolean commitsWereQuiescent = store.preventFurtherCommits();
            try {
                store.interruptActiveOperation();
            } catch (SQLException exception) {
                logger.log(Level.WARNING, "Could not interrupt the active Money database operation.", exception);
            }
            List<Runnable> abandoned = executor.shutdownNow();
            abandoned.forEach(runnable -> {
                if (runnable instanceof ServiceTask task) {
                    task.reject();
                }
            });
            try {
                terminated = executor.awaitTermination(
                        config.shutdownTimeoutMillis(),
                        TimeUnit.MILLISECONDS);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                terminated = false;
            }
            if (!terminated) {
                state.set(MoneyServiceState.FAILED);
                return shutdownReport(
                        true,
                        commitsWereQuiescent
                                ? "SHUTDOWN_TIMEOUT"
                                : "SHUTDOWN_COMMIT_OUTCOME_UNKNOWN");
            }
            closeStoreAfterTermination();
            return shutdownReport(true, state.get() == MoneyServiceState.CLOSED
                    ? "SHUTDOWN_TIMEOUT_RECOVERED"
                    : "SHUTDOWN_TIMEOUT");
        }
        closeStoreAfterTermination();
        return shutdownReport(false, state.get() == MoneyServiceState.CLOSED ? "" : "SHUTDOWN_FAILURE");
    }

    public CompletableFuture<com.shotzok.economy.bank.CashResult> prepareCash(com.shotzok.economy.bank.CashPlan plan) {
        Objects.requireNonNull(plan);
        return submitBank(permit -> store.prepareCash(plan, permit));
    }

    public CompletableFuture<com.shotzok.economy.bank.CashResult> completeCash(UUID operation, UUID player, byte[] proof) {
        byte[] immutable = proof.clone();
        return submitBank(permit -> store.completeCash(operation, player, immutable, permit));
    }

    public CompletableFuture<Optional<com.shotzok.economy.bank.CashPlan>> pendingCash(UUID player) {
        return submitBank(permit -> store.pendingCash(player, permit));
    }
    public CompletableFuture<Optional<com.shotzok.economy.bank.CashOperation>> cashOperation(UUID operation) {
        return submitBank(permit -> store.cashOperation(operation, permit));
    }
    public CompletableFuture<Boolean> checkoutRecorded(UUID operation) {
        return submitBank(permit -> store.checkoutRecorded(operation, permit));
    }
    public CompletableFuture<List<com.shotzok.economy.bank.CashCaseEvent>> cashCaseHistory(long id, long before) {
        if (id <= 0 || before < 0) throw new IllegalArgumentException("Invalid history page");
        return submitBank(permit -> store.cashCaseHistory(id, before, permit));
    }

    public CompletableFuture<Long> flagCash(com.shotzok.economy.bank.CashToken token, String action, String evidence) {
        return submitBank(permit -> store.flagCash(token, action, evidence, permit));
    }

    public CompletableFuture<List<com.shotzok.economy.bank.DupeCase>> cashCases(long beforeId, int limit) {
        return submitBank(permit -> store.cashCases(beforeId, limit, permit));
    }
    public CompletableFuture<List<com.shotzok.economy.bank.DupeCase>> cashCases(long beforeId, int limit, String filter) {
        if (!java.util.Set.of("ALL", "OPEN", "INVESTIGATING", "CLOSED", "PENDING").contains(filter)) throw new IllegalArgumentException("Invalid filter");
        return submitBank(permit -> store.cashCases(beforeId, limit, filter, permit));
    }
    public CompletableFuture<Long> flagCashStack(List<com.shotzok.economy.bank.CashToken> tokens, String action, String evidence) {
        var snapshot = List.copyOf(tokens);
        if (snapshot.isEmpty() || snapshot.size() > 64) throw new IllegalArgumentException("Invalid cash stack");
        return submitBank(permit -> store.flagCashStack(snapshot, action, evidence, permit));
    }

    public CompletableFuture<Boolean> reviewCash(long id, String actor, String action, String detail) {
        return submitBank(permit -> store.reviewCash(id, actor, action, detail, permit));
    }
    @Override public CompletableFuture<Boolean> reviewCash(long id, long version, String actor, String action, String detail) {
        return submitBank(permit -> store.reviewCash(id, version, actor, action, detail, permit));
    }

    public CompletableFuture<List<com.shotzok.economy.bank.DupeCase>> cashNotifications() {
        return submitBank(store::cashNotifications);
    }

    public CompletableFuture<Boolean> acknowledgeCashNotification(long id, long version) {
        return submitBank(permit -> store.acknowledgeCashNotification(id, version, permit));
    }

    public CompletableFuture<com.shotzok.economy.bank.CashResult> resolveCash(long id, long expectedVersion, UUID operation,
            UUID recipient, String actor, String action, String reason) {
        return submitBank(permit -> store.resolveCash(id, expectedVersion, operation, recipient, actor, action, reason, permit));
    }

    public CompletableFuture<com.shotzok.economy.bank.BankSnapshot> bankSnapshot(UUID player) {
        Objects.requireNonNull(player, "player");
        return submitBank(permit -> store.bankSnapshot(player, permit));
    }

    public CompletableFuture<Boolean> configureBankTax(int basisPoints) {
        if (basisPoints < 0 || basisPoints > 10_000) throw new IllegalArgumentException("Invalid bank tax rate");
        return submitBank(permit -> store.configureBankTax(basisPoints, permit));
    }

    @Override
    public CompletableFuture<Boolean> configureBankTax(int dailyBasisPoints, int periodDays) {
        if (dailyBasisPoints < 0 || dailyBasisPoints > 10_000) throw new IllegalArgumentException("Invalid bank tax rate");
        com.shotzok.economy.bank.BankTaxAccrual.periodMillis(periodDays);
        // The period is applied on the worker only once the rate is accepted.
        return submitBank(permit -> store.configureBankTax(dailyBasisPoints, periodDays, permit));
    }

    /**
     * Sets how many whole UTC days pass between bank-tax collections. Takes effect at the
     * next accrual; it does not change how much tax accrues, only when it is removed.
     */
    public void setBankTaxPeriodDays(int periodDays) {
        store.bankTaxPeriodDays(periodDays);
    }

    public CompletableFuture<Long> sweepBankTax(long afterAccount, int limit) {
        return submitBank(permit -> store.sweepBankTax(afterAccount, limit, permit));
    }

    private <T> CompletableFuture<T> submitBank(BankMutation<T> operation) {
        long permit = routingGate.capturePermit();
        if (permit < 0) return CompletableFuture.failedFuture(new IllegalStateException("ROUTING_CONFLICT"));
        CompletableFuture<T> future = new CompletableFuture<>();
        admit(() -> {
            try {
                T result = operation.run(permit);
                if (forcedShutdown.get() || !routingGate.permitStillValid(permit)) {
                    fail(future, new IllegalStateException("BANK_OUTCOME_UNKNOWN"));
                } else deliver(future, result);
            } catch (MoneyStoreException exception) {
                handleStoreFailure(exception);
                fail(future, new IllegalStateException(exception.failureCode(), exception));
            } catch (RuntimeException exception) {
                state.set(MoneyServiceState.FAILED);
                fail(future, exception);
            }
        }, () -> fail(future, new IllegalStateException(admissionFailureCode())));
        return future;
    }

    @FunctionalInterface private interface BankMutation<T> {
        T run(long permit) throws MoneyStoreException;
    }

    private CompletableFuture<MoneyTransactionResult> submit(MoneyTransactionRequest request) {
        CanonicalNullCheck.validate(request);
        long permit = routingGate.capturePermit();
        if (permit < 0L) {
            return CompletableFuture.completedFuture(unavailableTransaction(
                    request.transactionId(),
                    MoneyTransactionStatus.ROUTING_CONFLICT,
                    "ROUTING_CONFLICT"));
        }
        CompletableFuture<MoneyTransactionResult> future = new CompletableFuture<>();
        admit(
                () -> {
                    if (!routingGate.permitStillValid(permit)) {
                        deliver(future, unavailableTransaction(
                                request.transactionId(),
                                MoneyTransactionStatus.ROUTING_CONFLICT,
                                "ROUTING_CONFLICT"));
                        return;
                    }
                    try {
                        MoneyTransactionResult result = store.apply(request, permit);
                        MoneyTransactionResult outcome;
                        if (forcedShutdown.get()
                                && result.status() != MoneyTransactionStatus.SERVICE_CLOSING
                                && result.status() != MoneyTransactionStatus.ROUTING_CONFLICT) {
                            outcome = new MoneyTransactionResult(
                                    result.transactionId(),
                                    MoneyTransactionStatus.COMMIT_OUTCOME_UNKNOWN,
                                    result.originalStatus(),
                                    result.completedAt(),
                                    "FORCED_SHUTDOWN_OUTCOME_UNKNOWN");
                        } else if (result.status() == MoneyTransactionStatus.ROUTING_CONFLICT) {
                            outcome = result;
                        } else {
                            boolean exposed = routingGate.runIfPermitValid(
                                    permit,
                                    () -> {
                                    });
                            outcome = exposed
                                    ? result
                                    : new MoneyTransactionResult(
                                        result.transactionId(),
                                        MoneyTransactionStatus.ROUTING_CONFLICT,
                                        result.originalStatus(),
                                        result.completedAt(),
                                        "ROUTING_CONFLICT_AFTER_COMMIT");
                        }
                        deliver(future, outcome);
                    } catch (MoneyStoreException exception) {
                        handleStoreFailure(exception);
                        deliver(future, unavailableTransaction(
                                request.transactionId(),
                                "COMMIT_OUTCOME_UNKNOWN".equals(exception.failureCode())
                                        ? MoneyTransactionStatus.COMMIT_OUTCOME_UNKNOWN
                                        : MoneyTransactionStatus.STORAGE_UNAVAILABLE,
                                exception.failureCode()));
                    }
                },
                () -> deliver(future, unavailableTransaction(
                        request.transactionId(),
                        state.get() == MoneyServiceState.CLOSING
                                ? MoneyTransactionStatus.SERVICE_CLOSING
                                : MoneyTransactionStatus.STORAGE_UNAVAILABLE,
                        admissionFailureCode())));
        return future;
    }

    // ---------------------------------------------------------------------------------
    // Bounty
    // ---------------------------------------------------------------------------------

    @Override
    public CompletableFuture<BountyPlacementResult> place(
            UUID contributionId,
            UUID targetId,
            UUID contributorId,
            MoneyAmount amount,
            MoneyAmount maximumAggregate
    ) {
        Objects.requireNonNull(contributionId, "contributionId");
        Objects.requireNonNull(targetId, "targetId");
        Objects.requireNonNull(contributorId, "contributorId");
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(maximumAggregate, "maximumAggregate");
        return submitBountyMutation(
                permit -> store.placeBounty(
                        contributionId,
                        targetId,
                        contributorId,
                        amount,
                        maximumAggregate,
                        permit),
                (status, failureCode) ->
                        BountyPlacementResult.failed(contributionId, status, failureCode),
                BountyPlacementResult::status);
    }

    @Override
    public CompletableFuture<BountyPayoutResult> payout(
            UUID targetId,
            UUID recipientId,
            String cause
    ) {
        Objects.requireNonNull(targetId, "targetId");
        Objects.requireNonNull(recipientId, "recipientId");
        Objects.requireNonNull(cause, "cause");
        return submitBountyMutation(
                permit -> store.payoutBounty(targetId, recipientId, cause, permit),
                (status, failureCode) ->
                        BountyPayoutResult.unsettled(targetId, status, recipientId, failureCode),
                BountyPayoutResult::status);
    }

    @Override
    public CompletableFuture<List<BountyAggregateSnapshot>> activeBounties(int limit) {
        return submitSellRead(() -> store.activeBounties(limit));
    }

    @Override
    public CompletableFuture<BountyReconciliationReport> reconcile() {
        CompletableFuture<BountyReconciliationReport> future = new CompletableFuture<>();
        admitReconciliation(
                () -> {
                    try {
                        deliver(future, store.bountyReconciliation());
                    } catch (MoneyStoreException exception) {
                        handleStoreFailure(exception);
                        deliver(future, BountyReconciliationReport.unavailable(
                                "Bounty reconciliation failed [" + exception.failureCode() + "]."));
                    } catch (RuntimeException exception) {
                        state.set(MoneyServiceState.FAILED);
                        logger.log(
                                Level.SEVERE,
                                "Bounty reconciliation encountered corrupt persisted state.",
                                exception);
                        deliver(future, BountyReconciliationReport.unavailable(
                                "Bounty reconciliation failed closed."));
                    }
                },
                () -> deliver(future, BountyReconciliationReport.unavailable(
                        "Bounty reconciliation unavailable [" + admissionFailureCode() + "].")));
        return future;
    }

    /**
     * Runs a bounty mutation under the same routing, forced-shutdown and failure mapping
     * discipline as sell settlement, so bounty value can never be exposed as settled unless
     * the Money commit is durable and routing stayed safe across it.
     */
    private <T> CompletableFuture<T> submitBountyMutation(
            BountyMutation<T> operation,
            BiFunction<BountyStorageStatus, String, T> unavailable,
            Function<T, BountyStorageStatus> statusOf
    ) {
        long permit = routingGate.capturePermit();
        if (permit < 0L) {
            return CompletableFuture.completedFuture(unavailable.apply(
                    BountyStorageStatus.ROUTING_CONFLICT,
                    "ROUTING_CONFLICT"));
        }
        CompletableFuture<T> future = new CompletableFuture<>();
        admit(
                () -> {
                    if (!routingGate.permitStillValid(permit)) {
                        deliver(future, unavailable.apply(
                                BountyStorageStatus.ROUTING_CONFLICT,
                                "ROUTING_CONFLICT"));
                        return;
                    }
                    try {
                        T result = operation.run(permit);
                        BountyStorageStatus status = statusOf.apply(result);
                        final T outcome;
                        if (forcedShutdown.get()
                                && status != BountyStorageStatus.ROUTING_CONFLICT
                                && status != BountyStorageStatus.SERVICE_CLOSING) {
                            outcome = unavailable.apply(
                                    BountyStorageStatus.COMMIT_OUTCOME_UNKNOWN,
                                    "FORCED_SHUTDOWN_OUTCOME_UNKNOWN");
                        } else if (status == BountyStorageStatus.ROUTING_CONFLICT) {
                            outcome = result;
                        } else {
                            boolean exposed = routingGate.runIfPermitValid(permit, () -> {
                            });
                            outcome = exposed
                                    ? result
                                    : unavailable.apply(
                                            BountyStorageStatus.ROUTING_CONFLICT,
                                            "ROUTING_CONFLICT_AFTER_COMMIT");
                        }
                        deliver(future, outcome);
                    } catch (MoneyStoreException exception) {
                        handleStoreFailure(exception);
                        BountyStorageStatus status = switch (exception.failureCode()) {
                            case "ROUTING_CONFLICT" -> BountyStorageStatus.ROUTING_CONFLICT;
                            case "SERVICE_CLOSING" -> BountyStorageStatus.SERVICE_CLOSING;
                            case "COMMIT_OUTCOME_UNKNOWN" ->
                                    BountyStorageStatus.COMMIT_OUTCOME_UNKNOWN;
                            default -> BountyStorageStatus.STORAGE_UNAVAILABLE;
                        };
                        deliver(future, unavailable.apply(status, exception.failureCode()));
                    } catch (RuntimeException exception) {
                        state.set(MoneyServiceState.FAILED);
                        logger.log(
                                Level.SEVERE,
                                "Bounty mutation encountered corrupt or invalid persisted state.",
                                exception);
                        deliver(future, unavailable.apply(
                                BountyStorageStatus.STORAGE_UNAVAILABLE,
                                "BOUNTY_STORAGE_FAILURE"));
                    }
                },
                () -> deliver(future, unavailable.apply(
                        BountyStorageStatus.STORAGE_UNAVAILABLE,
                        admissionFailureCode())));
        return future;
    }

    @FunctionalInterface
    private interface BountyMutation<T> {
        T run(long routingPermit) throws MoneyStoreException;
    }

    private CompletableFuture<SellStorageResult> submitSellMutation(
            UUID saleId,
            SellMutation operation
    ) {
        long permit = routingGate.capturePermit();
        if (permit < 0L) {
            return CompletableFuture.completedFuture(unavailableSell(
                    saleId,
                    SellStorageStatus.ROUTING_CONFLICT,
                    "ROUTING_CONFLICT"));
        }
        CompletableFuture<SellStorageResult> future = new CompletableFuture<>();
        admit(
                () -> {
                    if (!routingGate.permitStillValid(permit)) {
                        deliver(future, unavailableSell(
                                saleId,
                                SellStorageStatus.ROUTING_CONFLICT,
                                "ROUTING_CONFLICT"));
                        return;
                    }
                    try {
                        SellStorageResult result = operation.run(permit);
                        SellStorageResult outcome;
                        if (forcedShutdown.get()
                                && result.status() != SellStorageStatus.ROUTING_CONFLICT
                                && result.status() != SellStorageStatus.SERVICE_CLOSING) {
                            outcome = unavailableSell(
                                    saleId,
                                    SellStorageStatus.COMMIT_OUTCOME_UNKNOWN,
                                    "FORCED_SHUTDOWN_OUTCOME_UNKNOWN");
                        } else if (result.status() == SellStorageStatus.ROUTING_CONFLICT) {
                            outcome = result;
                        } else {
                            boolean exposed = routingGate.runIfPermitValid(permit, () -> {
                            });
                            outcome = exposed
                                    ? result
                                    : unavailableSell(
                                            saleId,
                                            SellStorageStatus.ROUTING_CONFLICT,
                                            "ROUTING_CONFLICT_AFTER_COMMIT");
                        }
                        deliver(future, outcome);
                    } catch (MoneyStoreException exception) {
                        handleStoreFailure(exception);
                        SellStorageStatus status = switch (exception.failureCode()) {
                            case "ROUTING_CONFLICT" -> SellStorageStatus.ROUTING_CONFLICT;
                            case "SERVICE_CLOSING" -> SellStorageStatus.SERVICE_CLOSING;
                            case "COMMIT_OUTCOME_UNKNOWN" -> SellStorageStatus.COMMIT_OUTCOME_UNKNOWN;
                            default -> SellStorageStatus.STORAGE_UNAVAILABLE;
                        };
                        deliver(future, unavailableSell(
                                saleId,
                                status,
                                exception.failureCode()));
                    }
                },
                () -> deliver(future, unavailableSell(
                        saleId,
                        state.get() == MoneyServiceState.CLOSING
                                || state.get() == MoneyServiceState.CLOSED
                                ? SellStorageStatus.SERVICE_CLOSING
                                : state.get() == MoneyServiceState.ROUTING_CONFLICT
                                ? SellStorageStatus.ROUTING_CONFLICT
                                : SellStorageStatus.STORAGE_UNAVAILABLE,
                        admissionFailureCode())));
        return future;
    }

    private CompletableFuture<NativeSellSessionResult> submitNativeSellMutation(
            UUID sessionId,
            NativeSellMutation operation
    ) {
        long permit = routingGate.capturePermit();
        if (permit < 0L) {
            return CompletableFuture.completedFuture(unavailableNativeSell(
                    SellStorageStatus.ROUTING_CONFLICT, "ROUTING_CONFLICT"));
        }
        CompletableFuture<NativeSellSessionResult> future = new CompletableFuture<>();
        admit(
                () -> {
                    if (!routingGate.permitStillValid(permit)) {
                        deliver(future, unavailableNativeSell(
                                SellStorageStatus.ROUTING_CONFLICT,
                                "ROUTING_CONFLICT"));
                        return;
                    }
                    try {
                        NativeSellSessionResult result = operation.run(permit);
                        NativeSellSessionResult outcome;
                        if (forcedShutdown.get()
                                && result.status() != SellStorageStatus.ROUTING_CONFLICT
                                && result.status() != SellStorageStatus.SERVICE_CLOSING) {
                            outcome = unavailableNativeSell(
                                    SellStorageStatus.COMMIT_OUTCOME_UNKNOWN,
                                    "FORCED_SHUTDOWN_OUTCOME_UNKNOWN");
                        } else if (result.status() == SellStorageStatus.ROUTING_CONFLICT) {
                            outcome = result;
                        } else {
                            boolean exposed = routingGate.runIfPermitValid(permit, () -> {
                            });
                            outcome = exposed ? result : unavailableNativeSell(
                                    SellStorageStatus.ROUTING_CONFLICT,
                                    "ROUTING_CONFLICT_AFTER_COMMIT");
                        }
                        deliver(future, outcome);
                    } catch (MoneyStoreException exception) {
                        handleStoreFailure(exception);
                        SellStorageStatus status = switch (exception.failureCode()) {
                            case "ROUTING_CONFLICT" -> SellStorageStatus.ROUTING_CONFLICT;
                            case "SERVICE_CLOSING" -> SellStorageStatus.SERVICE_CLOSING;
                            case "COMMIT_OUTCOME_UNKNOWN" -> SellStorageStatus.COMMIT_OUTCOME_UNKNOWN;
                            default -> SellStorageStatus.STORAGE_UNAVAILABLE;
                        };
                        deliver(future, unavailableNativeSell(status, exception.failureCode()));
                    }
                },
                () -> deliver(future, unavailableNativeSell(
                        state.get() == MoneyServiceState.CLOSING
                                || state.get() == MoneyServiceState.CLOSED
                                ? SellStorageStatus.SERVICE_CLOSING
                                : state.get() == MoneyServiceState.ROUTING_CONFLICT
                                ? SellStorageStatus.ROUTING_CONFLICT
                                : SellStorageStatus.STORAGE_UNAVAILABLE,
                        admissionFailureCode())));
        return future;
    }

    private NativeSellSessionResult unavailableNativeSell(
            SellStorageStatus status,
            String failureCode
    ) {
        return new NativeSellSessionResult(status, Optional.empty(), failureCode);
    }

    private CompletableFuture<AuctionStorageResult> submitAuctionMutation(
            UUID subjectId,
            AuctionMutation operation
    ) {
        long permit = routingGate.capturePermit();
        if (permit < 0L) {
            return CompletableFuture.completedFuture(unavailableAuction(
                    subjectId,
                    AuctionStorageStatus.ROUTING_CONFLICT,
                    "ROUTING_CONFLICT"));
        }
        CompletableFuture<AuctionStorageResult> future = new CompletableFuture<>();
        admit(
                () -> {
                    if (!routingGate.permitStillValid(permit)) {
                        deliver(future, unavailableAuction(
                                subjectId,
                                AuctionStorageStatus.ROUTING_CONFLICT,
                                "ROUTING_CONFLICT"));
                        return;
                    }
                    try {
                        AuctionStorageResult result = operation.run(permit);
                        if (forcedShutdown.get()) {
                            deliver(future, unavailableAuction(
                                    subjectId,
                                    AuctionStorageStatus.COMMIT_OUTCOME_UNKNOWN,
                                    "FORCED_SHUTDOWN_OUTCOME_UNKNOWN"));
                        } else if (!routingGate.permitStillValid(permit)) {
                            deliver(future, unavailableAuction(
                                    subjectId,
                                    AuctionStorageStatus.ROUTING_CONFLICT,
                                    "ROUTING_CONFLICT_AFTER_COMMIT"));
                        } else {
                            deliver(future, result);
                        }
                    } catch (MoneyStoreException exception) {
                        handleStoreFailure(exception);
                        deliver(future, unavailableAuction(
                                subjectId,
                                auctionFailureStatus(exception.failureCode()),
                                exception.failureCode()));
                    }
                },
                () -> deliver(future, unavailableAuction(
                        subjectId,
                        state.get() == MoneyServiceState.CLOSING
                                || state.get() == MoneyServiceState.CLOSED
                                ? AuctionStorageStatus.SERVICE_CLOSING
                                : state.get() == MoneyServiceState.ROUTING_CONFLICT
                                ? AuctionStorageStatus.ROUTING_CONFLICT
                                : AuctionStorageStatus.STORAGE_UNAVAILABLE,
                        admissionFailureCode())));
        return future;
    }

    private CompletableFuture<List<AuctionStorageResult>> submitAuctionMutationList(
            AuctionMutationList operation
    ) {
        long permit = routingGate.capturePermit();
        if (permit < 0L) {
            return CompletableFuture.failedFuture(
                    new IllegalStateException("Auction storage unavailable [ROUTING_CONFLICT]."));
        }
        CompletableFuture<List<AuctionStorageResult>> future = new CompletableFuture<>();
        admit(
                () -> {
                    try {
                        List<AuctionStorageResult> result = operation.run(permit);
                        if (forcedShutdown.get()
                                || !routingGate.permitStillValid(permit)) {
                            fail(future, new IllegalStateException(
                                    "Auction mutation outcome is unavailable after authority change."));
                        } else {
                            deliver(future, result);
                        }
                    } catch (MoneyStoreException exception) {
                        handleStoreFailure(exception);
                        fail(future, new IllegalStateException(
                                "Auction storage mutation failed ["
                                        + exception.failureCode() + "].",
                                exception));
                    }
                },
                () -> fail(future, new IllegalStateException(
                        "Auction storage mutation unavailable ["
                                + admissionFailureCode() + "].")));
        return future;
    }

    private <T> CompletableFuture<T> submitAuctionRead(AuctionRead<T> operation) {
        CompletableFuture<T> future = new CompletableFuture<>();
        admitReconciliation(
                () -> {
                    try {
                        deliver(future, operation.run());
                    } catch (MoneyStoreException exception) {
                        handleStoreFailure(exception);
                        fail(future, new IllegalStateException(
                                "Auction storage read failed ["
                                        + exception.failureCode() + "].",
                                exception));
                    }
                },
                () -> fail(future, new IllegalStateException(
                        "Auction storage read unavailable ["
                                + admissionFailureCode() + "].")));
        return future;
    }

    private <T> CompletableFuture<T> submitOperatorRead(OperatorRead<T> operation) {
        CompletableFuture<T> future = new CompletableFuture<>();
        admitReconciliation(
                () -> {
                    try {
                        deliver(future, operation.run());
                    } catch (MoneyStoreException exception) {
                        handleStoreFailure(exception);
                        fail(future, new IllegalStateException(
                                "Money operator read unavailable ["
                                        + exception.failureCode() + "].",
                                exception));
                    } catch (RuntimeException exception) {
                        fail(future, exception);
                    }
                },
                () -> fail(future, new IllegalStateException(
                        "Money operator read unavailable ["
                                + admissionFailureCode() + "].")));
        return future;
    }

    private static AuctionStorageStatus auctionFailureStatus(String code) {
        return switch (code) {
            case "ROUTING_CONFLICT" -> AuctionStorageStatus.ROUTING_CONFLICT;
            case "SERVICE_CLOSING" -> AuctionStorageStatus.SERVICE_CLOSING;
            case "COMMIT_OUTCOME_UNKNOWN" -> AuctionStorageStatus.COMMIT_OUTCOME_UNKNOWN;
            default -> AuctionStorageStatus.STORAGE_UNAVAILABLE;
        };
    }

    private static AuctionStorageResult unavailableAuction(
            UUID subjectId,
            AuctionStorageStatus status,
            String code
    ) {
        return new AuctionStorageResult(
                subjectId,
                status,
                Optional.empty(),
                Optional.empty(),
                code);
    }

    private static void validateAuctionLimit(int limit, int maximum) {
        if (limit < 1 || limit > maximum) {
            throw new IllegalArgumentException(
                    "Auction page limit must be between 1 and " + maximum + ".");
        }
    }

    private static void validateOperatorPage(int page, int pageSize) {
        if (page < 1 || page > 100_000 || pageSize < 1 || pageSize > 50) {
            throw new IllegalArgumentException(
                    "Operator page must be 1..100000 with page size 1..50.");
        }
        Math.multiplyExact(page - 1, pageSize);
    }

    private <T> CompletableFuture<T> submitSellRead(SellRead<T> operation) {
        CompletableFuture<T> future = new CompletableFuture<>();
        admitReconciliation(
                () -> {
                    try {
                        deliver(future, operation.run());
                    } catch (MoneyStoreException exception) {
                        handleStoreFailure(exception);
                        fail(future, new IllegalStateException(
                                "Sell storage read failed [" + exception.failureCode() + "].",
                                exception));
                    } catch (RuntimeException exception) {
                        state.set(MoneyServiceState.FAILED);
                        logger.log(
                                Level.SEVERE,
                                "Sell storage read encountered corrupt or invalid persisted state.",
                                exception);
                        fail(future, new IllegalStateException(
                                "Sell storage read failed closed.",
                                exception));
                    }
                },
                () -> fail(future, new IllegalStateException(
                        "Sell storage read unavailable [" + admissionFailureCode() + "].")));
        return future;
    }

    private void validateSellPage(long afterSequence, int limit) {
        if (afterSequence < 0L || limit < 1 || limit > 100) {
            throw new IllegalArgumentException(
                    "Sell receipt/outbox page must have a non-negative cursor and limit 1..100.");
        }
    }

    private boolean admit(Runnable operation, Runnable rejected) {
        return admit(operation, rejected, false);
    }

    private boolean admitReconciliation(Runnable operation, Runnable rejected) {
        return admit(operation, rejected, true);
    }

    private boolean admit(
            Runnable operation,
            Runnable rejected,
            boolean allowRoutingConflict
    ) {
        synchronized (lifecycleLock) {
            MoneyServiceState current = state.get();
            if (current != MoneyServiceState.READY
                    && !(allowRoutingConflict && current == MoneyServiceState.ROUTING_CONFLICT)) {
                rejectedOperations.incrementAndGet();
                rejected.run();
                return false;
            }
            if (executor.getQueue().size() >= config.queueCapacity()) {
                rejectedOperations.incrementAndGet();
                rejected.run();
                return false;
            }
            ServiceTask task = new ServiceTask(operation, rejected);
            try {
                executor.execute(task);
                acceptedOperations.incrementAndGet();
                return true;
            } catch (RejectedExecutionException exception) {
                rejectedOperations.incrementAndGet();
                rejected.run();
                return false;
            }
        }
    }

    private void handleStoreFailure(MoneyStoreException exception) {
        if (exception.fatal()) {
            state.set(MoneyServiceState.FAILED);
            logger.log(Level.SEVERE, "Money storage entered fail-closed state: "
                    + safeMessage(exception), exception);
        } else {
            logger.warning("Money storage operation unavailable: " + safeMessage(exception));
        }
    }

    private String admissionFailureCode() {
        return switch (state.get()) {
            case STARTING -> "STARTING";
            case ROUTING_CONFLICT -> "ROUTING_CONFLICT";
            case CLOSING, CLOSED -> "SHUTTING_DOWN";
            case FAILED -> "STORAGE_FAILED";
            default -> "OVERLOADED";
        };
    }

    private MoneyBalanceResult unavailableBalance(UUID playerId, String failureCode) {
        MoneyBalanceStatus status = state.get() == MoneyServiceState.CLOSING
                || state.get() == MoneyServiceState.CLOSED
                ? MoneyBalanceStatus.SERVICE_CLOSING
                : MoneyBalanceStatus.STORAGE_UNAVAILABLE;
        return new MoneyBalanceResult(playerId, status, Optional.empty(), failureCode);
    }

    private MoneyLeaderboardResult unavailableLeaderboard(String failureCode) {
        MoneyBalanceStatus status = switch (state.get()) {
            case ROUTING_CONFLICT -> MoneyBalanceStatus.ROUTING_CONFLICT;
            case CLOSING, CLOSED -> MoneyBalanceStatus.SERVICE_CLOSING;
            default -> MoneyBalanceStatus.STORAGE_UNAVAILABLE;
        };
        return new MoneyLeaderboardResult(status, List.of(), failureCode);
    }

    private MoneyTransactionResult unavailableTransaction(
            UUID operationId,
            MoneyTransactionStatus status,
            String failureCode
    ) {
        return new MoneyTransactionResult(
                operationId,
                status,
                status,
                Instant.ofEpochMilli(Math.max(0L, clock.millis())),
                failureCode);
    }

    private SellStorageResult unavailableSell(
            UUID saleId,
            SellStorageStatus status,
            String failureCode
    ) {
        return new SellStorageResult(
                saleId,
                status,
                Optional.empty(),
                failureCode);
    }

    private MoneyIntegrityReport unavailableIntegrity(String failureCode) {
        return new MoneyIntegrityReport(
                MoneyIntegrityStatus.UNAVAILABLE,
                Instant.ofEpochMilli(Math.max(0L, clock.millis())),
                0L,
                0L,
                0L,
                0L,
                List.of(failureCode),
                false);
    }

    private <T> void deliver(CompletableFuture<T> future, T value) {
        Runnable delivery = () -> future.complete(value);
        try {
            completionExecutor.execute(delivery);
        } catch (RejectedExecutionException exception) {
            Thread.startVirtualThread(delivery);
        }
    }

    private void fail(CompletableFuture<?> future, Throwable failure) {
        Runnable delivery = () -> future.completeExceptionally(failure);
        try {
            completionExecutor.execute(delivery);
        } catch (RejectedExecutionException exception) {
            Thread.startVirtualThread(delivery);
        }
    }

    private MoneyShutdownReport shutdownReport(boolean timedOut, String failureCode) {
        return new MoneyShutdownReport(
                state.get(),
                acceptedOperations.get(),
                completedOperations.get(),
                rejectedOperations.get(),
                timedOut,
                failureCode);
    }

    private void closeStoreAfterTermination() {
        try {
            store.close();
            state.compareAndSet(MoneyServiceState.CLOSING, MoneyServiceState.CLOSED);
        } catch (SQLException | IOException | RuntimeException | LinkageError exception) {
            state.set(MoneyServiceState.FAILED);
            logger.log(Level.SEVERE, "Could not release Money storage after worker termination.", exception);
        }
    }

    private String safeMessage(Throwable exception) {
        String message = exception.getMessage();
        if (message == null || message.isBlank()) {
            return exception.getClass().getSimpleName();
        }
        String safe = message.replaceAll("[\\r\\n\\t]", " ");
        return safe.length() > 256 ? safe.substring(0, 256) : safe;
    }

    private final class ServiceTask implements Runnable {
        private final Runnable operation;
        private final Runnable rejected;

        private ServiceTask(Runnable operation, Runnable rejected) {
            this.operation = operation;
            this.rejected = rejected;
        }

        @Override
        public void run() {
            try {
                MoneyServiceState current = state.get();
                if (current == MoneyServiceState.FAILED
                        || current == MoneyServiceState.CLOSED) {
                    reject();
                    return;
                }
                operation.run();
            } finally {
                completedOperations.incrementAndGet();
            }
        }

        private void reject() {
            rejectedOperations.incrementAndGet();
            rejected.run();
        }
    }

    private final class CloseTask implements Runnable {
        @Override
        public void run() {
            try {
                store.close();
                state.compareAndSet(MoneyServiceState.CLOSING, MoneyServiceState.CLOSED);
            } catch (SQLException | IOException | RuntimeException | LinkageError exception) {
                state.set(MoneyServiceState.FAILED);
                logger.log(Level.SEVERE, "Could not close Money storage cleanly.", exception);
            }
        }
    }

    private static final class CanonicalNullCheck {
        private CanonicalNullCheck() {
        }

        private static void validate(MoneyTransactionRequest request) {
            Objects.requireNonNull(request, "request");
        }
    }

    @FunctionalInterface
    private interface SellMutation {
        SellStorageResult run(long permit) throws MoneyStoreException;
    }

    @FunctionalInterface
    private interface NativeSellMutation {
        NativeSellSessionResult run(long permit) throws MoneyStoreException;
    }

    @FunctionalInterface
    private interface SellRead<T> {
        T run() throws MoneyStoreException;
    }

    @FunctionalInterface
    private interface AuctionMutation {
        AuctionStorageResult run(long permit) throws MoneyStoreException;
    }

    @FunctionalInterface
    private interface AuctionMutationList {
        List<AuctionStorageResult> run(long permit) throws MoneyStoreException;
    }

    @FunctionalInterface
    private interface AuctionRead<T> {
        T run() throws MoneyStoreException;
    }

    @FunctionalInterface
    private interface OperatorRead<T> {
        T run() throws MoneyStoreException;
    }
}
