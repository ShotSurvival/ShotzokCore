package com.shotzok.economy.money.persistence;

import com.shotzok.bounty.BountyAggregateSnapshot;
import com.shotzok.bounty.BountyOperationIds;
import com.shotzok.bounty.BountyPayoutResult;
import com.shotzok.bounty.BountyPlacementResult;
import com.shotzok.bounty.BountyReconciliationReport;
import com.shotzok.bounty.BountyStorageStatus;
import com.shotzok.economy.auction.AuctionDeliverySnapshot;
import com.shotzok.economy.auction.AuctionIntegrityReport;
import com.shotzok.economy.auction.AuctionListingSnapshot;
import com.shotzok.economy.auction.AuctionListingState;
import com.shotzok.economy.auction.AuctionPreparedListing;
import com.shotzok.economy.auction.AuctionPurchaseRequest;
import com.shotzok.economy.auction.AuctionPageRequest;
import com.shotzok.economy.auction.AuctionStorageResult;
import com.shotzok.economy.auction.AuctionStorageStatus;
import com.shotzok.economy.auction.AuctionSellerNotificationSnapshot;
import com.shotzok.economy.money.LedgerDirection;
import com.shotzok.economy.money.LedgerPosting;
import com.shotzok.economy.money.MoneyAccountRef;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.MoneyBalanceResult;
import com.shotzok.economy.money.MoneyBalanceStatus;
import com.shotzok.economy.money.MoneyIntegrityReport;
import com.shotzok.economy.money.MoneyPlayerBalance;
import com.shotzok.economy.money.MoneyMetadata;
import com.shotzok.economy.money.MoneyOperationType;
import com.shotzok.economy.money.MoneySystemAccount;
import com.shotzok.economy.money.MoneyTransactionReason;
import com.shotzok.economy.money.MoneyTransactionRequest;
import com.shotzok.economy.money.MoneyTransactionResult;
import com.shotzok.economy.money.MoneyTransactionStatus;
import com.shotzok.economy.money.PlayerMoneyAccount;
import com.shotzok.economy.operations.MoneyAccountSnapshot;
import com.shotzok.economy.operations.MoneyHistoryEntry;
import com.shotzok.economy.operations.MoneyHistoryPage;
import com.shotzok.economy.money.config.MoneyConfig;
import com.shotzok.economy.money.config.MoneyIntegrityMode;
import com.shotzok.economy.money.persistence.MoneyPayloadCodec.CanonicalMoneyRequest;
import com.shotzok.economy.money.routing.MoneyRoutingGate;
import com.shotzok.economy.sell.CompletedSellReceipt;
import com.shotzok.economy.sell.CompletedSellOutboxEvent;
import com.shotzok.economy.sell.CompletedSellStreamHead;
import com.shotzok.economy.sell.NativeSellSessionResult;
import com.shotzok.economy.sell.NativeSellSessionSnapshot;
import com.shotzok.economy.sell.NativeSellSessionState;
import com.shotzok.economy.sell.SellPayloadCodec;
import com.shotzok.economy.sell.SellPreparedItem;
import com.shotzok.economy.sell.SellPreparedSale;
import com.shotzok.economy.sell.SellSagaSnapshot;
import com.shotzok.economy.sell.SellSagaState;
import com.shotzok.economy.sell.SellStorageResult;
import com.shotzok.economy.sell.SellStorageStatus;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteException;
import org.sqlite.SQLiteOpenMode;

final class SqliteMoneyStore {
    private final Path dataRoot;
    private final Path databasePath;
    private final Path backupDirectory;
    private final MoneyConfig config;
    private final MoneyRoutingGate routingGate;
    private final MoneyCommitGate commitGate;
    private final Logger logger;
    private final Clock clock;
    private final MoneyStoreFaultInjector faultInjector;
    private final MoneyPayloadCodec payloadCodec = new MoneyPayloadCodec();
    private final MoneyTransactionValidator validator;

    private volatile Connection connection;
    private AuctionSqlStore auctionStore;
    private BountySqlStore bountyStore;
    private BankTaxSqlStore bankTaxStore;
    private volatile int bankTaxPeriodDays = 1;
    private CashSqlStore cashStore;
    private AuctionIntegrityReport auctionIntegrityReport;
    private FileChannel lockChannel;
    private FileLock processLock;
    private MoneyIntegrityReport lastIntegrityReport;

    SqliteMoneyStore(
            Path dataRoot,
            Path databasePath,
            Path backupDirectory,
            MoneyConfig config,
            MoneyRoutingGate routingGate,
            MoneyCommitGate commitGate,
            Logger logger,
            Clock clock,
            MoneyStoreFaultInjector faultInjector
    ) {
        this.dataRoot = dataRoot.toAbsolutePath().normalize();
        this.databasePath = databasePath.toAbsolutePath().normalize();
        this.backupDirectory = backupDirectory.toAbsolutePath().normalize();
        this.config = config;
        this.routingGate = routingGate;
        this.commitGate = commitGate;
        this.logger = logger;
        this.clock = clock;
        this.faultInjector = faultInjector;
        this.validator = new MoneyTransactionValidator(config.maximumTransaction().cents());
    }

    MoneyIntegrityReport open() throws MoneyStoreException {
        try {
            faultInjector.at(MoneyStoreFaultInjector.FaultPoint.BEFORE_OPEN);
            Class.forName("org.sqlite.JDBC");
            boolean newDatabase = preparePathsAndLock();
            faultInjector.at(MoneyStoreFaultInjector.FaultPoint.AFTER_PROCESS_LOCK);
            if (!newDatabase) {
                preflightExistingDatabase();
            }
            this.connection = openConnection(newDatabase);
            sqliteIntegrityCheck(connection);
            MoneyBackupManager backupManager = new MoneyBackupManager(
                    backupDirectory,
                    config.backupRetentionCount(),
                    clock);
            new MoneySchemaMigrator(
                    MoneySchema.migrations(),
                    backupManager,
                    clock,
                    commitGate)
                    .migrate(connection, newDatabase);
            validateSchemaAndHistory(connection);
            this.auctionStore = new AuctionSqlStore(connection, clock);
            this.bountyStore = new BountySqlStore(connection, clock);
            this.bankTaxStore = new BankTaxSqlStore(connection,
                    (request, now) -> postMoneyInTransaction(request, now).result(),
                    config.maximumTransaction().cents(), () -> bankTaxPeriodDays);
            this.cashStore = new CashSqlStore(connection,
                    (request, now) -> postMoneyInTransaction(request, now).result(), checkout -> {
                        if (checkout.kind() == com.shotzok.economy.bank.CashCheckout.Kind.SHOP)
                            postMoneyInTransaction(checkout.shopRequest(), clock.millis());
                        else purchaseAuctionInTransaction(checkout.auctionRequest());
                    });
            this.auctionIntegrityReport = auctionStore.integrityReport();
            if (!auctionIntegrityReport.healthy()) {
                logger.severe(
                        "Auction storage failed startup reconciliation and remains unavailable: "
                                + String.join("; ", auctionIntegrityReport.violations()));
            }
            this.lastIntegrityReport = new MoneyIntegrityChecker(
                    connection,
                    payloadCodec,
                    clock).check("STARTUP");
            if (!lastIntegrityReport.healthy()) {
                throw new SQLException("Money ledger semantic integrity validation failed: "
                        + String.join("; ", lastIntegrityReport.violations()));
            }
            persistIntegrityHistoryIfOpen(lastIntegrityReport, "STARTUP");
            return lastIntegrityReport;
        } catch (ClassNotFoundException | SQLException | IOException | RuntimeException | LinkageError exception) {
            closeAfterFailure(exception);
            throw new MoneyStoreException(
                    "Could not establish Money storage integrity: " + safeMessage(exception),
                    exception,
                    true);
        }
    }

    MoneyBalanceResult balance(UUID playerId) throws MoneyStoreException {
        Objects.requireNonNull(playerId, "playerId");
        ensureOpen();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT account.state, projection.balance_cents
                FROM money_accounts account
                LEFT JOIN money_balance_projection projection
                    ON projection.account_id = account.account_id
                WHERE account.player_uuid = ? AND account.kind = 'PLAYER'
                """)) {
            statement.setBytes(1, MoneySql.uuidBytes(playerId));
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return new MoneyBalanceResult(
                            playerId,
                            MoneyBalanceStatus.AVAILABLE,
                            Optional.of(MoneyAmount.ZERO),
                            "");
                }
                if (!"ACTIVE".equals(result.getString("state"))) {
                    return new MoneyBalanceResult(
                            playerId,
                            MoneyBalanceStatus.ACCOUNT_BLOCKED,
                            Optional.empty(),
                            "ACCOUNT_BLOCKED");
                }
                if (result.getObject("balance_cents") == null) {
                    throw new SQLException("Player Money account has no balance projection.");
                }
                long cents = result.getLong("balance_cents");
                if (cents < 0L || cents > MoneyAmount.HARD_MAX_CENTS || result.next()) {
                    throw new SQLException("Player Money projection is invalid.");
                }
                return new MoneyBalanceResult(
                        playerId,
                        MoneyBalanceStatus.AVAILABLE,
                        Optional.of(MoneyAmount.ofCents(cents)),
                        "");
            }
        } catch (SQLException | IllegalArgumentException exception) {
            throw storageFailure("Could not read Money balance.", exception);
        }
    }

    List<MoneyPlayerBalance> topPlayerBalances(int limit) throws MoneyStoreException {
        if (limit < 1 || limit > 500) {
            throw new IllegalArgumentException("Money leaderboard limit must be 1..500.");
        }
        ensureOpen();
        List<MoneyPlayerBalance> rows = new ArrayList<>(limit);
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT account.player_uuid, projection.balance_cents
                FROM money_accounts account
                JOIN money_balance_projection projection
                  ON projection.account_id = account.account_id
                WHERE account.kind = 'PLAYER'
                  AND account.state = 'ACTIVE'
                  AND projection.balance_cents > 0
                ORDER BY projection.balance_cents DESC, account.player_uuid ASC
                LIMIT ?
                """)) {
            statement.setInt(1, limit);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    rows.add(new MoneyPlayerBalance(
                            MoneySql.uuid(result.getBytes("player_uuid")),
                            MoneyAmount.ofCents(result.getLong("balance_cents"))));
                }
            }
            return List.copyOf(rows);
        } catch (SQLException | IllegalArgumentException exception) {
            throw storageFailure("Could not read Money leaderboard.", exception);
        }
    }

    com.shotzok.economy.money.MoneyEconomyInsights insights(long from, long to, long previousFrom,
            long previousTo, Instant now) throws MoneyStoreException {
        ensureOpen();
        try {
            return MoneyAnalyticsQueries.insights(connection, from, to, previousFrom, previousTo, now);
        } catch (SQLException failure) {
            throw storageFailure("Could not read economy insights.", failure);
        }
    }

    /** Staff analytics: the sum of all player balances. SELECT only. */
    long playerMoneySupplyCents() throws MoneyStoreException {
        ensureOpen();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT COALESCE(SUM(projection.balance_cents), 0)
                FROM money_accounts account
                JOIN money_balance_projection projection
                  ON projection.account_id = account.account_id
                WHERE account.kind = 'PLAYER'
                """);
             ResultSet result = statement.executeQuery()) {
            return result.next() ? result.getLong(1) : 0L;
        } catch (SQLException exception) {
            throw storageFailure("Could not read the Money supply.", exception);
        }
    }

    /**
     * Staff analytics: posted credits per reason decided in {@code [fromMs, toMs)}.
     * SELECT only; see {@link com.shotzok.economy.money.MoneyActivity}.
     */
    com.shotzok.economy.money.MoneyActivity activity(long fromMs, long toMs, int topSellers)
            throws MoneyStoreException {
        if (fromMs < 0L || toMs < fromMs || topSellers < 0 || topSellers > 10) {
            throw new IllegalArgumentException("Money activity window or limit is invalid.");
        }
        ensureOpen();
        long sell = 0L;
        long sellCount = 0L;
        long auction = 0L;
        long auctionCount = 0L;
        long bankTax = 0L;
        long paymentTax = 0L;
        long transfers = 0L;
        long transferCount = 0L;
        try {
            try (PreparedStatement statement = connection.prepareStatement(
                    """
                    SELECT transaction_row.reason_code, account.kind,
                           COALESCE(account.system_code, '') AS system_code,
                           SUM(entry.delta_cents) AS credited,
                           COUNT(DISTINCT transaction_row.operation_id) AS operations
                    FROM money_transactions transaction_row
                    JOIN money_ledger_entries entry
                      ON entry.operation_id = transaction_row.operation_id
                    JOIN money_accounts account
                      ON account.account_id = entry.account_id
                    WHERE transaction_row.state = 'POSTED'
                      AND transaction_row.decided_at_ms >= ?
                      AND transaction_row.decided_at_ms < ?
                      AND transaction_row.reason_code IN (
                          'SELL', 'AUCTION_SETTLEMENT', 'BANK_TAX',
                          'PLAYER_TRANSFER', 'TAXED_PLAYER_TRANSFER')
                      AND entry.delta_cents > 0
                    GROUP BY transaction_row.reason_code, account.kind, account.system_code
                    """)) {
                statement.setLong(1, fromMs);
                statement.setLong(2, toMs);
                try (ResultSet result = statement.executeQuery()) {
                    while (result.next()) {
                        String reason = result.getString("reason_code");
                        boolean player = "PLAYER".equals(result.getString("kind"));
                        String system = result.getString("system_code");
                        long credited = result.getLong("credited");
                        long operations = result.getLong("operations");
                        switch (reason) {
                            case "SELL" -> {
                                if (player) {
                                    sell += credited;
                                    sellCount += operations;
                                }
                            }
                            case "AUCTION_SETTLEMENT" -> {
                                if (player) {
                                    auction += credited;
                                    auctionCount += operations;
                                }
                            }
                            case "BANK_TAX" -> {
                                if (!player && MoneySystemAccount.BANK_TAX_SINK.id().equals(system)) {
                                    bankTax += credited;
                                }
                            }
                            default -> {
                                if (player) {
                                    transfers += credited;
                                    transferCount += operations;
                                } else if (MoneySystemAccount.PAYMENT_TAX_SINK.id().equals(system)) {
                                    paymentTax += credited;
                                }
                            }
                        }
                    }
                }
            }
            List<com.shotzok.economy.money.MoneyActivity.Seller> sellers = new ArrayList<>();
            if (topSellers > 0) {
                try (PreparedStatement statement = connection.prepareStatement(
                        """
                        SELECT account.player_uuid, SUM(entry.delta_cents) AS credited
                        FROM money_transactions transaction_row
                        JOIN money_ledger_entries entry
                          ON entry.operation_id = transaction_row.operation_id
                        JOIN money_accounts account
                          ON account.account_id = entry.account_id
                        WHERE transaction_row.state = 'POSTED'
                          AND transaction_row.reason_code = 'SELL'
                          AND transaction_row.decided_at_ms >= ?
                          AND transaction_row.decided_at_ms < ?
                          AND account.kind = 'PLAYER'
                          AND entry.delta_cents > 0
                        GROUP BY account.player_uuid
                        ORDER BY credited DESC, account.player_uuid ASC
                        LIMIT ?
                        """)) {
                    statement.setLong(1, fromMs);
                    statement.setLong(2, toMs);
                    statement.setInt(3, topSellers);
                    try (ResultSet result = statement.executeQuery()) {
                        while (result.next()) {
                            sellers.add(new com.shotzok.economy.money.MoneyActivity.Seller(
                                    MoneySql.uuid(result.getBytes("player_uuid")),
                                    result.getLong("credited")));
                        }
                    }
                }
            }
            return new com.shotzok.economy.money.MoneyActivity(sell, sellCount, auction,
                    auctionCount, bankTax, paymentTax, transfers, transferCount, sellers);
        } catch (SQLException exception) {
            throw storageFailure("Could not read Money activity.", exception);
        }
    }

    MoneyAccountSnapshot accountSnapshot(UUID playerId) throws MoneyStoreException {
        ensureOpen();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT account.state, projection.balance_cents, projection.revision
                FROM money_accounts account
                JOIN money_balance_projection projection ON projection.account_id = account.account_id
                WHERE account.kind = 'PLAYER' AND account.player_uuid = ?
                """)) {
            statement.setBytes(1, MoneySql.uuidBytes(playerId));
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) {
                    return new MoneyAccountSnapshot(playerId, MoneyAmount.ZERO, 0L, false);
                }
                MoneyAccountSnapshot snapshot = new MoneyAccountSnapshot(
                        playerId,
                        MoneyAmount.ofCents(rows.getLong("balance_cents")),
                        rows.getLong("revision"),
                        !"ACTIVE".equals(rows.getString("state")));
                if (rows.next()) {
                    throw new SQLException("Duplicate player Money account.");
                }
                return snapshot;
            }
        } catch (SQLException | IllegalArgumentException exception) {
            throw storageFailure("Could not inspect Money account.", exception);
        }
    }

    MoneyHistoryPage history(UUID playerId, int page, int pageSize)
            throws MoneyStoreException {
        ensureOpen();
        int offset = Math.multiplyExact(page - 1, pageSize);
        List<MoneyHistoryEntry> entries = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT entry.operation_id, entry.delta_cents,
                       transaction_row.decided_at_ms, transaction_row.reason_code,
                       transaction_row.operation_type,
                       COALESCE((
                         SELECT metadata_value FROM money_transaction_metadata
                         WHERE operation_id = entry.operation_id
                           AND metadata_key = 'admin.actor_name'
                       ), '') AS actor_name,
                       COALESCE((
                         SELECT metadata_value FROM money_transaction_metadata
                         WHERE operation_id = entry.operation_id
                           AND metadata_key = 'admin.operation'
                       ), '') AS admin_operation
                FROM money_ledger_entries entry
                JOIN money_accounts account ON account.account_id = entry.account_id
                JOIN money_transactions transaction_row
                  ON transaction_row.operation_id = entry.operation_id
                WHERE account.kind = 'PLAYER' AND account.player_uuid = ?
                  AND transaction_row.state = 'POSTED'
                ORDER BY transaction_row.decided_at_ms DESC,
                         entry.operation_id DESC, entry.ordinal
                LIMIT ? OFFSET ?
                """)) {
            statement.setBytes(1, MoneySql.uuidBytes(playerId));
            statement.setInt(2, pageSize + 1);
            statement.setInt(3, offset);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next() && entries.size() < pageSize + 1) {
                    long delta = rows.getLong("delta_cents");
                    if (delta == Long.MIN_VALUE || delta == 0L) {
                        throw new SQLException("Invalid signed Money history delta.");
                    }
                    UUID operationId = MoneySql.uuid(rows.getBytes("operation_id"));
                    String actor = rows.getString("actor_name");
                    String operation = rows.getString("admin_operation");
                    String summary = operation.isBlank() ? actor
                            : actor.isBlank() ? operation : operation + " by " + actor;
                    entries.add(new MoneyHistoryEntry(
                            operationId,
                            Instant.ofEpochMilli(rows.getLong("decided_at_ms")),
                            MoneyAmount.ofCents(Math.abs(delta)),
                            delta > 0L,
                            MoneyTransactionReason.valueOf(rows.getString("reason_code")),
                            MoneyOperationType.valueOf(rows.getString("operation_type")),
                            summary));
                }
            }
            boolean hasNext = entries.size() > pageSize;
            if (hasNext) {
                entries.remove(entries.size() - 1);
            }
            return new MoneyHistoryPage(page, pageSize, hasNext, entries);
        } catch (SQLException | IllegalArgumentException | ArithmeticException exception) {
            throw storageFailure("Could not read bounded Money history.", exception);
        }
    }

    AuctionStorageResult prepareAuction(
            AuctionPreparedListing listing,
            int maximumActive,
            long routingPermit
    ) throws MoneyStoreException {
        ensureOpen();
        Objects.requireNonNull(listing, "listing");
        if (maximumActive < 1 || maximumActive > 10_000) {
            throw new IllegalArgumentException("Invalid active auction listing limit.");
        }
        return sellTransaction(routingPermit, () -> {
            AuctionStorageResult result =
                    requireAuctionStore().prepare(listing, maximumActive);
            faultInjector.at(MoneyStoreFaultInjector.FaultPoint.AFTER_AUCTION_PREPARE);
            return result;
        });
    }

    AuctionStorageResult activateAuction(
            UUID listingId,
            byte[] proof,
            long routingPermit
    ) throws MoneyStoreException {
        ensureOpen();
        Objects.requireNonNull(listingId, "listingId");
        if (proof == null || proof.length != 32) {
            throw new IllegalArgumentException("Auction escrow proof must be SHA-256.");
        }
        return sellTransaction(
                routingPermit,
                () -> requireAuctionStore().activate(listingId, proof));
    }

    AuctionStorageResult abortAuctionPreparation(
            UUID listingId,
            UUID sellerId,
            byte[] proof,
            long routingPermit
    ) throws MoneyStoreException {
        ensureOpen();
        return sellTransaction(
                routingPermit,
                () -> requireAuctionStore().abortPreparation(
                        listingId,
                        sellerId,
                        proof));
    }

    AuctionStorageResult purchaseAuction(
            AuctionPurchaseRequest purchase,
            long routingPermit
    ) throws MoneyStoreException {
        ensureOpen();
        Objects.requireNonNull(purchase, "purchase");
        return sellTransaction(routingPermit, () -> purchaseAuctionInTransaction(purchase));
    }

    private AuctionStorageResult purchaseAuctionInTransaction(AuctionPurchaseRequest purchase) throws SQLException {
            AuctionSqlStore auctions = requireAuctionStore();
            byte[] auctionPayload = auctions.purchasePayloadHash(purchase);
            AuctionSqlStore.PurchaseAttempt previous =
                    auctions.findPurchaseAttempt(purchase.operationId());
            if (previous != null) {
                boolean matches = previous.listingId().equals(purchase.listingId())
                        && previous.expectedRevision() == purchase.expectedRevision()
                        && previous.buyerId().equals(purchase.buyerId())
                        && MessageDigest.isEqual(previous.payloadHash(), auctionPayload);
                AuctionListingSnapshot stored = auctions.findListing(purchase.listingId());
                if (!matches) {
                    logger.warning("SECURITY: auction purchase operation "
                            + purchase.operationId()
                            + " was reused with a different immutable payload.");
                    return auctionResult(
                            purchase.listingId(),
                            AuctionStorageStatus.CONFLICTING_IDEMPOTENCY_KEY,
                            stored,
                            "PURCHASE_IDEMPOTENCY_CONFLICT");
                }
                AuctionStorageStatus replayStatus =
                        previous.status() == AuctionStorageStatus.APPLIED
                                ? AuctionStorageStatus.ALREADY_APPLIED
                                : previous.status();
                return auctionResult(
                        purchase.listingId(),
                        replayStatus,
                        stored,
                        "");
            }

            AuctionListingSnapshot listing = auctions.findListing(purchase.listingId());
            if (listing == null) {
                return auctionResult(
                        purchase.listingId(),
                        AuctionStorageStatus.NOT_FOUND,
                        null,
                        "LISTING_NOT_FOUND");
            }
            if (listing.sellerId().equals(purchase.buyerId())) {
                auctions.insertPurchaseAttempt(
                        purchase,
                        auctionPayload,
                        AuctionStorageStatus.SELF_PURCHASE,
                        Math.max(0L, clock.millis()));
                return auctionResult(
                        purchase.listingId(),
                        AuctionStorageStatus.SELF_PURCHASE,
                        listing,
                        "SELF_PURCHASE");
            }
            if (listing.state() != AuctionListingState.ACTIVE) {
                auctions.insertPurchaseAttempt(
                        purchase,
                        auctionPayload,
                        AuctionStorageStatus.ILLEGAL_STATE,
                        Math.max(0L, clock.millis()));
                return auctionResult(
                        purchase.listingId(),
                        AuctionStorageStatus.ILLEGAL_STATE,
                        listing,
                        "LISTING_NOT_ACTIVE");
            }
            if (listing.revision() != purchase.expectedRevision()) {
                auctions.insertPurchaseAttempt(
                        purchase,
                        auctionPayload,
                        AuctionStorageStatus.STALE_VERSION,
                        Math.max(0L, clock.millis()));
                return auctionResult(
                        purchase.listingId(),
                        AuctionStorageStatus.STALE_VERSION,
                        listing,
                        "STALE_VERSION");
            }

            MoneyTransactionRequest money = new MoneyTransactionRequest(
                    purchase.operationId(),
                    MoneyOperationType.BALANCED_POSTING,
                    MoneyTransactionReason.AUCTION_SETTLEMENT,
                    List.of(
                            new LedgerPosting(
                                    new PlayerMoneyAccount(purchase.buyerId()),
                                    LedgerDirection.DEBIT,
                                    listing.price()),
                            new LedgerPosting(
                                    new PlayerMoneyAccount(listing.sellerId()),
                                    LedgerDirection.CREDIT,
                                    listing.price())),
                    MoneyMetadata.of(Map.of(
                            "auction.listing_id", listing.listingId().toString(),
                            "auction.listing_revision", String.valueOf(listing.revision()),
                            "auction.flow", "purchase")));
            CanonicalMoneyRequest canonical = payloadCodec.canonicalize(money);
            long now = Math.max(0L, clock.millis());
            ExistingTransaction existingMoney = findExisting(money.transactionId());
            if (existingMoney != null) {
                throw new SQLException(
                        "Auction purchase operation exists in Money without its auction attempt.");
            }
            settleBankTaxBeforeHeader(money, now);
            insertTransactionHeader(money, canonical, now);
            insertRequestPostings(money.transactionId(), canonical.postings());
            insertMetadata(money.transactionId(), money.metadata());
            MoneyTransactionValidator.ValidationResult validation = validator.validate(money);
            if (!validation.valid()) {
                MoneyTransactionResult rejected = reject(
                        money.transactionId(),
                        validation.status(),
                        validation.failureCode(),
                        now);
                insertAttempt(
                        money.transactionId(),
                        canonical.hash(),
                        rejected.status().name(),
                        false,
                        rejected.failureCode());
                AuctionStorageStatus status = mapAuctionRejection(rejected.status());
                return auctions.markSold(
                        listing,
                        purchase,
                        auctionPayload,
                        status,
                        rejected.failureCode(),
                        now);
            }
            LinkedHashMap<String, StoredAccount> accounts =
                    loadAccounts(canonical.postings(), now);
            MoneyTransactionResult businessRejection = validateProjectedBalances(
                    money.transactionId(),
                    canonical.postings(),
                    accounts,
                    now);
            if (businessRejection != null) {
                insertAttempt(
                        money.transactionId(),
                        canonical.hash(),
                        businessRejection.status().name(),
                        false,
                        businessRejection.failureCode());
                AuctionStorageStatus status = mapAuctionRejection(
                        businessRejection.status());
                return auctions.markSold(
                        listing,
                        purchase,
                        auctionPayload,
                        status,
                        businessRejection.failureCode(),
                        now);
            }
            insertLedgerEntries(money.transactionId(), canonical.postings(), accounts);
            finalizeTransaction(
                    money.transactionId(),
                    MoneyTransactionStatus.APPLIED,
                    "",
                    now);
            insertAttempt(
                    money.transactionId(),
                    canonical.hash(),
                    MoneyTransactionStatus.APPLIED.name(),
                    false,
                    "");
            faultInjector.at(
                    MoneyStoreFaultInjector.FaultPoint.AFTER_AUCTION_MONEY_POSTING);
            AuctionStorageResult result = auctions.markSold(
                    listing,
                    purchase,
                    auctionPayload,
                    AuctionStorageStatus.APPLIED,
                    "",
                    now);
            faultInjector.at(
                    MoneyStoreFaultInjector.FaultPoint.AFTER_AUCTION_DELIVERY_INTENT);
            return result;

    }

    AuctionStorageResult cancelAuction(
            UUID listingId,
            int expectedRevision,
            UUID sellerId,
            long routingPermit
    ) throws MoneyStoreException {
        ensureOpen();
        return sellTransaction(
                routingPermit,
                () -> requireAuctionStore().cancel(
                        listingId,
                        expectedRevision,
                        sellerId));
    }

    List<AuctionStorageResult> expireAuctions(
            Instant cutoff,
            int limit,
            long routingPermit
    ) throws MoneyStoreException {
        ensureOpen();
        return sellTransaction(
                routingPermit,
                () -> requireAuctionStore().expire(cutoff, limit));
    }

    Optional<AuctionListingSnapshot> auctionListing(UUID listingId)
            throws MoneyStoreException {
        ensureOpen();
        try {
            return Optional.ofNullable(requireAuctionStore().findListing(listingId));
        } catch (SQLException exception) {
            throw storageFailure("Could not read auction listing.", exception);
        }
    }

    List<AuctionListingSnapshot> activeAuctionListings(AuctionPageRequest request)
            throws MoneyStoreException {
        ensureOpen();
        try {
            return requireAuctionStore().activeListings(request);
        } catch (SQLException exception) {
            throw storageFailure("Could not read active auction listings.", exception);
        }
    }

    List<AuctionListingSnapshot> auctionListingsById(List<UUID> listingIds)
            throws MoneyStoreException {
        ensureOpen();
        try {
            return requireAuctionStore().listingsById(listingIds);
        } catch (SQLException exception) {
            throw storageFailure("Could not read auction listing batch.", exception);
        }
    }

    List<AuctionListingSnapshot> auctionListings(
            UUID sellerId,
            AuctionListingState state,
            long afterSequence,
            int limit
    ) throws MoneyStoreException {
        ensureOpen();
        try {
            return requireAuctionStore().listings(sellerId, state, afterSequence, limit);
        } catch (SQLException exception) {
            throw storageFailure("Could not read auction listings.", exception);
        }
    }

    Optional<AuctionDeliverySnapshot> auctionDelivery(UUID deliveryId, UUID ownerId) throws MoneyStoreException {
        ensureOpen();
        try {
            return Optional.ofNullable(requireAuctionStore().findDelivery(deliveryId))
                    .filter(delivery -> delivery.ownerId().equals(ownerId));
        } catch (SQLException exception) {
            throw storageFailure("Could not read auction delivery receipt.", exception);
        }
    }

    List<AuctionDeliverySnapshot> auctionClaims(UUID ownerId, int limit)
            throws MoneyStoreException {
        ensureOpen();
        try {
            return requireAuctionStore().claims(ownerId, limit);
        } catch (SQLException exception) {
            throw storageFailure("Could not read auction claims.", exception);
        }
    }

    List<AuctionSellerNotificationSnapshot> auctionNotifications(
            UUID sellerId,
            int limit
    ) throws MoneyStoreException {
        ensureOpen();
        try {
            return requireAuctionStore().notifications(sellerId, limit);
        } catch (SQLException exception) {
            throw storageFailure("Could not read auction seller notifications.", exception);
        }
    }

    AuctionStorageResult acknowledgeAuctionNotification(
            UUID notificationId,
            UUID sellerId,
            long routingPermit
    ) throws MoneyStoreException {
        ensureOpen();
        return sellTransaction(
                routingPermit,
                () -> requireAuctionStore().acknowledgeNotification(
                        notificationId, sellerId));
    }

    AuctionIntegrityReport auctionReconciliationReport() throws MoneyStoreException {
        ensureOpen();
        try {
            AuctionSqlStore store = auctionStore;
            if (store == null) {
                throw new SQLException("Auction storage is unavailable.");
            }
            AuctionIntegrityReport report = store.integrityReport();
            this.auctionIntegrityReport = report;
            return report;
        } catch (SQLException exception) {
            throw storageFailure("Could not reconcile auction storage.", exception);
        }
    }

    Optional<com.shotzok.economy.operations.AuctionOperatorModels.Inspection>
            auctionOperatorInspection(UUID listingId) throws MoneyStoreException {
        ensureOpen();
        try {
            return requireAuctionStore().operatorInspection(listingId);
        } catch (SQLException exception) {
            throw storageFailure("Could not inspect auction listing.", exception);
        }
    }

    com.shotzok.economy.operations.AuctionOperatorModels.HistoryPage
            auctionOperatorHistory(UUID playerId, int page, int pageSize)
            throws MoneyStoreException {
        ensureOpen();
        try {
            return requireAuctionStore().operatorHistory(playerId, page, pageSize);
        } catch (SQLException | ArithmeticException exception) {
            throw storageFailure("Could not read auction operator history.", exception);
        }
    }

    List<com.shotzok.economy.operations.AuctionOperatorModels.Inspection>
            auctionOperatorHolds(int page, int pageSize) throws MoneyStoreException {
        ensureOpen();
        try {
            return requireAuctionStore().operatorHolds(page, pageSize);
        } catch (SQLException | ArithmeticException exception) {
            throw storageFailure("Could not read auction recovery holds.", exception);
        }
    }

    AuctionStorageResult adminCancelAuction(
            com.shotzok.economy.operations.AuctionOperatorModels.AdminCancel request,
            long routingPermit
    ) throws MoneyStoreException {
        ensureOpen();
        return sellTransaction(routingPermit, () -> requireAuctionStore().adminCancel(request));
    }

    long verifiedBackupCount() {
        try {
            if (!Files.isDirectory(backupDirectory, LinkOption.NOFOLLOW_LINKS)
                    || Files.isSymbolicLink(backupDirectory)) {
                return 0L;
            }
            try (var paths = Files.list(backupDirectory)) {
                return paths.filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                        .filter(path -> path.getFileName().toString().matches(
                                ".+-v[0-9]+-money(?:-[0-9]+)?\\.db"))
                        .count();
            }
        } catch (IOException exception) {
            return 0L;
        }
    }

    AuctionStorageResult leaseAuctionDelivery(
            UUID deliveryId,
            UUID ownerId,
            UUID leaseToken,
            long routingPermit
    ) throws MoneyStoreException {
        ensureOpen();
        return sellTransaction(
                routingPermit,
                () -> requireAuctionStore().leaseDelivery(
                        deliveryId,
                        ownerId,
                        leaseToken));
    }

    AuctionStorageResult completeAuctionDelivery(
            UUID deliveryId,
            UUID ownerId,
            UUID leaseToken,
            byte[] proof,
            long routingPermit
    ) throws MoneyStoreException {
        ensureOpen();
        return sellTransaction(
                routingPermit,
                () -> requireAuctionStore().completeDelivery(
                        deliveryId,
                        ownerId,
                        leaseToken,
                        proof));
    }

    /**
     * Performs the last serialized capacity check before a caller is allowed
     * to remove any prepared sale item from player storage.
     */
    private String sellCapacityFailure(SellPreparedSale sale) throws SQLException {
        long amount = sale.total().cents();
        if (amount > config.maximumTransaction().cents()) {
            return "MAXIMUM_TRANSACTION_EXCEEDED";
        }

        long currentBalance = 0L;
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT account.kind, account.state, projection.balance_cents
                FROM money_accounts account
                LEFT JOIN money_balance_projection projection
                  ON projection.account_id = account.account_id
                WHERE account.player_uuid = ?
                """)) {
            statement.setBytes(1, MoneySql.uuidBytes(sale.playerId()));
            try (ResultSet result = statement.executeQuery()) {
                if (result.next()) {
                    if (!"PLAYER".equals(result.getString("kind"))) {
                        throw new SQLException("Sell target account has a non-player identity.");
                    }
                    if (!"ACTIVE".equals(result.getString("state"))) {
                        return "ACCOUNT_BLOCKED";
                    }
                    if (result.getObject("balance_cents") == null) {
                        throw new SQLException("Sell target account has no balance projection.");
                    }
                    currentBalance = result.getLong("balance_cents");
                    if (currentBalance < 0L
                            || currentBalance > MoneyAmount.HARD_MAX_CENTS) {
                        throw new SQLException("Sell target balance projection is invalid.");
                    }
                    if (result.next()) {
                        throw new SQLException("Sell target has duplicate Money accounts.");
                    }
                }
            }
        }

        long projected;
        try {
            projected = Math.addExact(currentBalance, amount);
        } catch (ArithmeticException exception) {
            return "MAXIMUM_BALANCE_EXCEEDED";
        }
        return projected > config.maximumBalance().cents()
                ? "MAXIMUM_BALANCE_EXCEEDED"
                : "";
    }

    NativeSellSessionResult openNativeSellSession(
            UUID sessionId,
            UUID playerId,
            byte[] baselineBytes,
            byte[] baselineSha256,
            long routingPermit
    ) throws MoneyStoreException {
        ensureOpen();
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(playerId, "playerId");
        byte[] bytes = Objects.requireNonNull(baselineBytes, "baselineBytes").clone();
        byte[] hash = Objects.requireNonNull(baselineSha256, "baselineSha256").clone();
        if (bytes.length < 1 || bytes.length > 8 * 1_048_576
                || hash.length != 32
                || !MessageDigest.isEqual(hash, SellPayloadCodec.sha256(bytes))) {
            throw new IllegalArgumentException("Invalid native sell baseline.");
        }
        return sellTransaction(routingPermit, () -> {
            NativeSellSessionSnapshot byId = findNativeSellSessionById(sessionId);
            if (byId != null) {
                boolean same = byId.playerId().equals(playerId)
                        && MessageDigest.isEqual(byId.baselineSha256(), hash);
                return nativeSellResult(
                        same ? SellStorageStatus.ALREADY_APPLIED
                                : SellStorageStatus.CONFLICTING_IDEMPOTENCY_KEY,
                        byId,
                        same ? "" : "CONFLICTING_IDEMPOTENCY_KEY");
            }
            Optional<NativeSellSessionSnapshot> active = findActiveNativeSellSession(playerId);
            if (active.isPresent()) {
                return nativeSellResult(
                        SellStorageStatus.ILLEGAL_STATE,
                        active.orElseThrow(),
                        "PLAYER_ALREADY_HAS_ACTIVE_NATIVE_SELL");
            }
            long now = Math.max(0L, clock.millis());
            try (PreparedStatement statement = connection.prepareStatement(
                    """
                    INSERT INTO sell_native_sessions(
                        session_id, player_uuid, state, revision,
                        baseline_bytes, baseline_sha256,
                        post_inventory_bytes, post_inventory_sha256, sale_id,
                        created_at_ms, updated_at_ms, failure_code
                    ) VALUES (?, ?, 'OPEN', 0, ?, ?, NULL, NULL, NULL, ?, ?, NULL)
                    """)) {
                statement.setBytes(1, MoneySql.uuidBytes(sessionId));
                statement.setBytes(2, MoneySql.uuidBytes(playerId));
                statement.setBytes(3, bytes);
                statement.setBytes(4, hash);
                statement.setLong(5, now);
                statement.setLong(6, now);
                if (statement.executeUpdate() != 1) {
                    throw new SQLException("Native sell session insert count was not one.");
                }
            }
            return nativeSellResult(
                    SellStorageStatus.APPLIED,
                    findNativeSellSessionById(sessionId),
                    "");
        });
    }

    SellStorageResult prepareNativeSell(
            SellPreparedSale sale,
            UUID sessionId,
            byte[] postInventoryBytes,
            byte[] postInventorySha256,
            long routingPermit
    ) throws MoneyStoreException {
        ensureOpen();
        Objects.requireNonNull(sale, "sale");
        Objects.requireNonNull(sessionId, "sessionId");
        byte[] bytes = Objects.requireNonNull(
                postInventoryBytes, "postInventoryBytes").clone();
        byte[] hash = Objects.requireNonNull(
                postInventorySha256, "postInventorySha256").clone();
        if (bytes.length < 1 || bytes.length > 8 * 1_048_576
                || hash.length != 32
                || !MessageDigest.isEqual(hash, SellPayloadCodec.sha256(bytes))) {
            throw new IllegalArgumentException("Invalid native sell post-inventory.");
        }
        return sellTransaction(routingPermit, () -> {
            NativeSellSessionSnapshot session = findNativeSellSessionById(sessionId);
            if (session == null || !session.playerId().equals(sale.playerId())) {
                return sellResult(
                        sale.saleId(), SellStorageStatus.NOT_FOUND, null,
                        "NATIVE_SELL_SESSION_NOT_FOUND");
            }
            if (session.state() == NativeSellSessionState.PREPARED) {
                SellSagaSnapshot existing = findSellById(sale.saleId());
                boolean same = sale.saleId().equals(session.saleId())
                        && existing != null
                        && MessageDigest.isEqual(existing.requestSha256(), sale.requestSha256())
                        && MessageDigest.isEqual(session.postInventorySha256(), hash);
                return sellResult(
                        sale.saleId(),
                        same ? SellStorageStatus.ALREADY_APPLIED
                                : SellStorageStatus.CONFLICTING_IDEMPOTENCY_KEY,
                        existing,
                        same ? "" : "CONFLICTING_IDEMPOTENCY_KEY");
            }
            if (session.state() != NativeSellSessionState.OPEN) {
                return sellResult(
                        sale.saleId(), SellStorageStatus.ILLEGAL_STATE, null,
                        "NATIVE_SELL_SESSION_NOT_OPEN");
            }
            SellStorageResult prepared = prepareSellInTransaction(sale);
            if (!prepared.accepted()) {
                return prepared;
            }
            long now = Math.max(0L, clock.millis());
            try (PreparedStatement statement = connection.prepareStatement(
                    """
                    UPDATE sell_native_sessions
                    SET state = 'PREPARED', revision = revision + 1,
                        post_inventory_bytes = ?, post_inventory_sha256 = ?,
                        sale_id = ?, updated_at_ms = ?, failure_code = NULL
                    WHERE session_id = ? AND state = 'OPEN' AND revision = 0
                    """)) {
                statement.setBytes(1, bytes);
                statement.setBytes(2, hash);
                statement.setBytes(3, MoneySql.uuidBytes(sale.saleId()));
                statement.setLong(4, now);
                statement.setBytes(5, MoneySql.uuidBytes(sessionId));
                if (statement.executeUpdate() != 1) {
                    throw new SQLException("Native sell prepare transition count was not one.");
                }
            }
            return prepared;
        });
    }

    NativeSellSessionResult transitionNativeSellSession(
            UUID sessionId,
            NativeSellSessionState expected,
            NativeSellSessionState target,
            String failureCode,
            long routingPermit
    ) throws MoneyStoreException {
        ensureOpen();
        return sellTransaction(routingPermit, () -> {
            NativeSellSessionSnapshot current = findNativeSellSessionById(sessionId);
            if (current == null) {
                return nativeSellResult(
                        SellStorageStatus.NOT_FOUND, null, "NATIVE_SELL_SESSION_NOT_FOUND");
            }
            if (current.state() == target) {
                return nativeSellResult(SellStorageStatus.ALREADY_APPLIED, current, "");
            }
            if (current.state() != expected || !expected.canTransitionTo(target)) {
                return nativeSellResult(
                        SellStorageStatus.ILLEGAL_STATE, current,
                        "ILLEGAL_NATIVE_SELL_SESSION_STATE");
            }
            long now = Math.max(0L, clock.millis());
            try (PreparedStatement statement = connection.prepareStatement(
                    """
                    UPDATE sell_native_sessions
                    SET state = ?, revision = revision + 1, updated_at_ms = ?, failure_code = ?
                    WHERE session_id = ? AND state = ? AND revision = ?
                    """)) {
                statement.setString(1, target.name());
                statement.setLong(2, now);
                if (failureCode == null || failureCode.isEmpty()) {
                    statement.setNull(3, java.sql.Types.VARCHAR);
                } else {
                    statement.setString(3, failureCode);
                }
                statement.setBytes(4, MoneySql.uuidBytes(sessionId));
                statement.setString(5, expected.name());
                statement.setInt(6, current.revision());
                if (statement.executeUpdate() != 1) {
                    throw new SQLException("Native sell transition count was not one.");
                }
            }
            return nativeSellResult(
                    SellStorageStatus.APPLIED,
                    findNativeSellSessionById(sessionId),
                    "");
        });
    }

    Optional<NativeSellSessionSnapshot> activeNativeSellSession(UUID playerId)
            throws MoneyStoreException {
        ensureOpen();
        try {
            return findActiveNativeSellSession(playerId);
        } catch (SQLException exception) {
            throw storageFailure("Could not load active native sell session.", exception);
        }
    }

    Optional<NativeSellSessionSnapshot> nativeSellSessionForSale(UUID saleId)
            throws MoneyStoreException {
        ensureOpen();
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT session_id FROM sell_native_sessions WHERE sale_id = ?")) {
            statement.setBytes(1, MoneySql.uuidBytes(saleId));
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return Optional.empty();
                }
                UUID sessionId = MoneySql.uuid(result.getBytes(1));
                if (result.next()) {
                    throw new SQLException("Sale has duplicate native sell sessions.");
                }
                return Optional.ofNullable(findNativeSellSessionById(sessionId));
            }
        } catch (SQLException exception) {
            throw storageFailure("Could not load native sell session by sale.", exception);
        }
    }

    SellStorageResult prepareSell(SellPreparedSale sale, long routingPermit)
            throws MoneyStoreException {
        ensureOpen();
        if (sale.items().stream().anyMatch(item -> !item.hasPlayerSourceSlot())) {
            return sellResult(sale.saleId(), SellStorageStatus.ILLEGAL_STATE, null,
                    "NATIVE_SELL_SESSION_REQUIRED");
        }
        return sellTransaction(routingPermit, () -> prepareSellInTransaction(sale));
    }

    SellStorageResult prepareChestSell(SellPreparedSale sale, byte[] source, long permit)
            throws MoneyStoreException {
        ensureOpen();
        if (sale.items().stream().anyMatch(SellPreparedItem::hasPlayerSourceSlot)) {
            return sellResult(sale.saleId(), SellStorageStatus.ILLEGAL_STATE, null, "CHEST_SOURCE_REQUIRED");
        }
        return sellTransaction(permit, () -> {
            byte[] hash = SellPayloadCodec.sha256(source);
            try (PreparedStatement query = connection.prepareStatement(
                    "SELECT source_sha256 FROM sell_chest_sources WHERE sale_id = ?")) {
                query.setBytes(1, MoneySql.uuidBytes(sale.saleId()));
                try (ResultSet row = query.executeQuery()) {
                    if (row.next() && !MessageDigest.isEqual(hash, row.getBytes(1))) {
                        return sellResult(sale.saleId(), SellStorageStatus.CONFLICTING_IDEMPOTENCY_KEY,
                                null, "CHEST_SOURCE_CONFLICT");
                    }
                }
            }
            if (findSellById(sale.saleId()) != null) {
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT 1 FROM sell_chest_sources WHERE sale_id = ?")) {
                    query.setBytes(1, MoneySql.uuidBytes(sale.saleId()));
                    try (ResultSet row = query.executeQuery()) {
                        if (!row.next()) return sellResult(sale.saleId(),
                                SellStorageStatus.CONFLICTING_IDEMPOTENCY_KEY, null, "CHEST_SOURCE_CONFLICT");
                    }
                }
            }
            SellStorageResult prepared = prepareSellInTransaction(sale);
            if (prepared.accepted()) {
                try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT OR IGNORE INTO sell_chest_sources(sale_id, source_bytes, source_sha256) VALUES (?, ?, ?)")) {
                    insert.setBytes(1, MoneySql.uuidBytes(sale.saleId()));
                    insert.setBytes(2, source);
                    insert.setBytes(3, hash);
                    insert.executeUpdate();
                }
            }
            return prepared;
        });
    }

    java.util.Map<UUID, byte[]> pendingChestSales() throws MoneyStoreException {
        ensureOpen();
        try (PreparedStatement query = connection.prepareStatement(
                "SELECT sale_id, source_bytes, source_sha256 FROM sell_chest_sources WHERE released = 0");
             ResultSet rows = query.executeQuery()) {
            java.util.Map<UUID, byte[]> result = new java.util.LinkedHashMap<>();
            while (rows.next()) {
                byte[] source = rows.getBytes(2);
                if (!MessageDigest.isEqual(SellPayloadCodec.sha256(source), rows.getBytes(3))) {
                    throw new SQLException("Chest source checksum mismatch.");
                }
                result.put(MoneySql.uuid(rows.getBytes(1)), source);
            }
            return result;
        } catch (SQLException exception) {
            throw storageFailure("Could not load chest sell sources.", exception);
        }
    }

    SellStorageResult releaseChestSell(UUID saleId, long permit) throws MoneyStoreException {
        return sellTransaction(permit, () -> {
            SellSagaSnapshot saga = findSellById(saleId);
            if (saga == null || !(saga.state() == SellSagaState.COMPLETED
                    || saga.state() == SellSagaState.RETURNED || saga.state() == SellSagaState.CANCELLED)) {
                return sellResult(saleId, SellStorageStatus.ILLEGAL_STATE, saga, "CHEST_NOT_TERMINAL");
            }
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE sell_chest_sources SET released = 1 WHERE sale_id = ?")) {
                update.setBytes(1, MoneySql.uuidBytes(saleId));
                requireSingleUpdate(update, "release chest sell");
            }
            return sellResult(saleId, SellStorageStatus.APPLIED, saga, "");
        });
    }

    private SellStorageResult prepareSellInTransaction(SellPreparedSale sale)
            throws SQLException {
            SellSagaSnapshot existing = findSellById(sale.saleId());
            long now = Math.max(0L, clock.millis());
            if (existing != null) {
                boolean same = MessageDigest.isEqual(
                        existing.requestSha256(),
                        sale.requestSha256());
                insertSellAttempt(
                        sale.saleId(),
                        sale.requestSha256(),
                        same ? SellStorageStatus.ALREADY_APPLIED : SellStorageStatus.CONFLICTING_IDEMPOTENCY_KEY,
                        same,
                        same ? "" : "CONFLICTING_IDEMPOTENCY_KEY",
                        now);
                if (!same) {
                    logger.warning("SECURITY: conflicting immutable sell payload for sale "
                            + sale.saleId() + "; no item or Money state changed.");
                }
                return sellResult(
                        sale.saleId(),
                        same ? SellStorageStatus.ALREADY_APPLIED : SellStorageStatus.CONFLICTING_IDEMPOTENCY_KEY,
                        existing,
                        same ? "" : "CONFLICTING_IDEMPOTENCY_KEY");
            }
            Optional<SellSagaSnapshot> active = findActiveSellByPlayer(sale.playerId());
            if (active.isPresent()) {
                return sellResult(
                        sale.saleId(),
                        SellStorageStatus.ILLEGAL_STATE,
                        active.get(),
                        "PLAYER_ALREADY_HAS_ACTIVE_SELL");
            }
            String capacityFailure = sellCapacityFailure(sale);
            if (!capacityFailure.isEmpty()) {
                return sellResult(
                        sale.saleId(),
                        SellStorageStatus.MONEY_REJECTED,
                        null,
                        capacityFailure);
            }
            insertSellSaga(sale, now);
            insertSellItems(sale);
            insertSellTransition(
                    sale.saleId(),
                    0,
                    null,
                    SellSagaState.PREPARED,
                    "DURABLE_PREPARE",
                    sale.itemManifestSha256(),
                    now);
            insertSellAttempt(
                    sale.saleId(),
                    sale.requestSha256(),
                    SellStorageStatus.APPLIED,
                    false,
                    "",
                    now);
            return sellResult(
                    sale.saleId(),
                    SellStorageStatus.APPLIED,
                    findSellById(sale.saleId()),
                    "");
    }

    private Optional<NativeSellSessionSnapshot> findActiveNativeSellSession(UUID playerId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT session_id
                FROM sell_native_sessions
                WHERE player_uuid = ? AND state IN ('OPEN', 'PREPARED')
                """)) {
            statement.setBytes(1, MoneySql.uuidBytes(playerId));
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return Optional.empty();
                }
                UUID sessionId = MoneySql.uuid(result.getBytes(1));
                if (result.next()) {
                    throw new SQLException("Player has duplicate active native sell sessions.");
                }
                return Optional.ofNullable(findNativeSellSessionById(sessionId));
            }
        }
    }

    private NativeSellSessionSnapshot findNativeSellSessionById(UUID sessionId)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT player_uuid, state, revision,
                    baseline_bytes, baseline_sha256,
                    post_inventory_bytes, post_inventory_sha256,
                    sale_id, created_at_ms, failure_code
                FROM sell_native_sessions
                WHERE session_id = ?
                """)) {
            statement.setBytes(1, MoneySql.uuidBytes(sessionId));
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return null;
                }
                byte[] saleBytes = result.getBytes("sale_id");
                NativeSellSessionSnapshot snapshot = new NativeSellSessionSnapshot(
                        sessionId,
                        MoneySql.uuid(result.getBytes("player_uuid")),
                        NativeSellSessionState.valueOf(result.getString("state")),
                        result.getInt("revision"),
                        result.getBytes("baseline_bytes"),
                        result.getBytes("baseline_sha256"),
                        result.getBytes("post_inventory_bytes"),
                        result.getBytes("post_inventory_sha256"),
                        saleBytes == null ? null : MoneySql.uuid(saleBytes),
                        Instant.ofEpochMilli(result.getLong("created_at_ms")),
                        result.getString("failure_code"));
                if (result.next()) {
                    throw new SQLException("Duplicate native sell session identity.");
                }
                return snapshot;
            }
        }
    }

    private NativeSellSessionResult nativeSellResult(
            SellStorageStatus status,
            NativeSellSessionSnapshot session,
            String failureCode
    ) {
        return new NativeSellSessionResult(
                status, Optional.ofNullable(session), failureCode);
    }

    SellStorageResult transitionSell(
            UUID saleId,
            SellSagaState expected,
            SellSagaState target,
            byte[] proofSha256,
            String failureCode,
            long routingPermit
    ) throws MoneyStoreException {
        ensureOpen();
        Objects.requireNonNull(saleId, "saleId");
        Objects.requireNonNull(expected, "expected");
        Objects.requireNonNull(target, "target");
        byte[] proof = proofSha256 == null ? null : proofSha256.clone();
        if (proof != null && proof.length != 32) {
            throw new IllegalArgumentException("Sell transition proof must be SHA-256.");
        }
        String safeFailure = failureCode == null ? "" : failureCode;
        if (safeFailure.length() > 96) {
            throw new IllegalArgumentException("Sell transition failure code is too long.");
        }
        return sellTransaction(routingPermit, () -> {
            SellSagaSnapshot current = findSellById(saleId);
            if (current == null) {
                return sellResult(saleId, SellStorageStatus.NOT_FOUND, null, "SELL_NOT_FOUND");
            }
            if (target == SellSagaState.COMPLETED
                    || target == SellSagaState.RETURN_PENDING) {
                return sellResult(
                        saleId,
                        SellStorageStatus.ILLEGAL_STATE,
                        current,
                        "SETTLEMENT_TRANSITION_REQUIRES_ATOMIC_MONEY_PATH");
            }
            if ((target == SellSagaState.ESCROWED
                    || target == SellSagaState.RETURNED)
                    && (proof == null || !MessageDigest.isEqual(
                    proof,
                    SellPayloadCodec.recoveryProof(
                            saleId,
                            current.itemManifestSha256(),
                            target.name())))) {
                return sellResult(
                        saleId,
                        SellStorageStatus.ILLEGAL_STATE,
                        current,
                        "PLAYERDATA_BARRIER_PROOF_REQUIRED");
            }
            if (current.state() == target) {
                return sellResult(saleId, SellStorageStatus.ALREADY_APPLIED, current, "");
            }
            if (current.state() != expected) {
                return sellResult(saleId, SellStorageStatus.ILLEGAL_STATE, current, "ILLEGAL_SELL_STATE");
            }
            if (!expected.canTransitionTo(target)) {
                return sellResult(
                        saleId,
                        SellStorageStatus.ILLEGAL_STATE,
                        current,
                        "ILLEGAL_SELL_TRANSITION");
            }
            long now = Math.max(0L, clock.millis());
            int revision = current.revision() + 1;
            try (PreparedStatement statement = connection.prepareStatement(
                    """
                    UPDATE sell_sagas
                    SET state = ?, revision = ?,
                        escrowed_at_ms = CASE
                            WHEN ? = 'ESCROWED' THEN ?
                            ELSE escrowed_at_ms
                        END,
                        terminal_at_ms = CASE
                            WHEN ? IN ('COMPLETED', 'CANCELLED', 'RETURNED', 'MANUAL_HOLD') THEN ?
                            ELSE terminal_at_ms
                        END,
                        failure_code = ?
                    WHERE sale_id = ? AND state = ? AND revision = ?
                    """)) {
                statement.setString(1, target.name());
                statement.setInt(2, revision);
                statement.setString(3, target.name());
                statement.setLong(4, now);
                statement.setString(5, target.name());
                statement.setLong(6, now);
                if (safeFailure.isBlank()) {
                    statement.setNull(7, java.sql.Types.VARCHAR);
                } else {
                    statement.setString(7, safeFailure);
                }
                statement.setBytes(8, MoneySql.uuidBytes(saleId));
                statement.setString(9, expected.name());
                statement.setInt(10, current.revision());
                requireSingleUpdate(statement, "advance sell saga");
            }
            insertSellTransition(
                    saleId,
                    revision,
                    expected,
                    target,
                    safeFailure.isBlank() ? target.name() : safeFailure,
                    proof,
                    now);
            return sellResult(saleId, SellStorageStatus.APPLIED, findSellById(saleId), "");
        });
    }

    SellStorageResult settleEscrowedSell(UUID saleId, long routingPermit)
            throws MoneyStoreException {
        ensureOpen();
        Objects.requireNonNull(saleId, "saleId");
        return sellTransaction(routingPermit, () -> {
            SellSagaSnapshot saga = findSellById(saleId);
            if (saga == null) {
                return sellResult(saleId, SellStorageStatus.NOT_FOUND, null, "SELL_NOT_FOUND");
            }
            if (saga.state() == SellSagaState.COMPLETED) {
                return sellResult(saleId, SellStorageStatus.ALREADY_APPLIED, saga, "");
            }
            if (saga.state() != SellSagaState.ESCROWED) {
                return sellResult(saleId, SellStorageStatus.ILLEGAL_STATE, saga, "SELL_NOT_ESCROWED");
            }

            MoneyTransactionRequest request = sellMoneyRequest(saga);
            CanonicalMoneyRequest canonical = payloadCodec.canonicalize(request);

            long completedAt;
            ExistingTransaction existing = findExisting(request.transactionId());
            if (existing != null) {
                MoneyTransactionResult replay = replayExisting(request, canonical, existing);
                insertAttempt(
                        request.transactionId(),
                        canonical.hash(),
                        replay.status().name(),
                        replay.status() != MoneyTransactionStatus.CONFLICTING_IDEMPOTENCY_KEY,
                        replay.failureCode());
                if (replay.status() == MoneyTransactionStatus.CONFLICTING_IDEMPOTENCY_KEY) {
                    logger.warning("SECURITY: sell " + saleId
                            + " collided with a different Money transaction payload; "
                            + "the escrow was placed in manual hold.");
                    SellSagaSnapshot held = advanceSellState(
                            saga,
                            SellSagaState.MANUAL_HOLD,
                            "MONEY_IDEMPOTENCY_CONFLICT",
                            canonical.hash(),
                            Math.max(0L, clock.millis()));
                    return sellResult(
                            saleId,
                            SellStorageStatus.CONFLICTING_IDEMPOTENCY_KEY,
                            held,
                            "MONEY_IDEMPOTENCY_CONFLICT");
                }
                if (replay.originalStatus() != MoneyTransactionStatus.APPLIED) {
                    SellSagaSnapshot pending = advanceSellState(
                            saga,
                            SellSagaState.RETURN_PENDING,
                            "MONEY_" + replay.originalStatus().name(),
                            canonical.hash(),
                            Math.max(0L, clock.millis()));
                    return sellResult(
                            saleId,
                            SellStorageStatus.MONEY_REJECTED,
                            pending,
                            replay.failureCode());
                }
                completedAt = replay.completedAt().toEpochMilli();
            } else {
                long now = Math.max(0L, clock.millis());
                settleBankTaxBeforeHeader(request, now);
                insertTransactionHeader(request, canonical, now);
                insertRequestPostings(request.transactionId(), canonical.postings());
                insertMetadata(request.transactionId(), request.metadata());
                faultInjector.at(MoneyStoreFaultInjector.FaultPoint.AFTER_TRANSACTION_HEADER);

                MoneyTransactionValidator.ValidationResult validation =
                        validator.validate(request);
                if (!validation.valid()) {
                    MoneyTransactionResult rejected = reject(
                            request.transactionId(),
                            validation.status(),
                            validation.failureCode(),
                            now);
                    insertAttempt(
                            request.transactionId(),
                            canonical.hash(),
                            rejected.status().name(),
                            false,
                            rejected.failureCode());
                    SellSagaSnapshot pending = advanceSellState(
                            saga,
                            SellSagaState.RETURN_PENDING,
                            "MONEY_" + rejected.status().name(),
                            canonical.hash(),
                            now);
                    return sellResult(
                            saleId,
                            SellStorageStatus.MONEY_REJECTED,
                            pending,
                            rejected.failureCode());
                }

                LinkedHashMap<String, StoredAccount> accounts =
                        loadAccounts(canonical.postings(), now);
                MoneyTransactionResult businessRejection = validateProjectedBalances(
                        request.transactionId(),
                        canonical.postings(),
                        accounts,
                        now);
                if (businessRejection != null) {
                    insertAttempt(
                            request.transactionId(),
                            canonical.hash(),
                            businessRejection.status().name(),
                            false,
                            businessRejection.failureCode());
                    SellSagaSnapshot pending = advanceSellState(
                            saga,
                            SellSagaState.RETURN_PENDING,
                            "MONEY_" + businessRejection.status().name(),
                            canonical.hash(),
                            now);
                    return sellResult(
                            saleId,
                            SellStorageStatus.MONEY_REJECTED,
                            pending,
                            businessRejection.failureCode());
                }

                faultInjector.at(MoneyStoreFaultInjector.FaultPoint.BEFORE_SELL_MONEY_POSTING);
                insertLedgerEntries(request.transactionId(), canonical.postings(), accounts);
                finalizeTransaction(
                        request.transactionId(),
                        MoneyTransactionStatus.APPLIED,
                        "",
                        now);
                insertAttempt(
                        request.transactionId(),
                        canonical.hash(),
                        MoneyTransactionStatus.APPLIED.name(),
                        false,
                        "");
                faultInjector.at(MoneyStoreFaultInjector.FaultPoint.AFTER_SELL_MONEY_POSTING);
                completedAt = now;
            }

            verifyExactSellMoneyProof(saga);
            byte[] receiptCanonical = SellPayloadCodec.receiptCanonical(saga, completedAt);
            byte[] receiptHash = SellPayloadCodec.sha256(receiptCanonical);
            faultInjector.at(MoneyStoreFaultInjector.FaultPoint.BEFORE_SELL_RECEIPT);
            insertSellReceipt(saga, receiptCanonical, receiptHash, completedAt);
            insertSellOutbox(saga, receiptCanonical, receiptHash, completedAt);
            SellSagaSnapshot completed = advanceSellState(
                    saga,
                    SellSagaState.COMPLETED,
                    "",
                    receiptHash,
                    completedAt);
            faultInjector.at(MoneyStoreFaultInjector.FaultPoint.AFTER_SELL_RECEIPT);
            return sellResult(saleId, SellStorageStatus.APPLIED, completed, "");
        });
    }

    Optional<SellSagaSnapshot> activeSell(UUID playerId) throws MoneyStoreException {
        ensureOpen();
        try {
            Optional<SellSagaSnapshot> active = findActiveSellByPlayer(playerId);
            if (active.isPresent()) {
                try (PreparedStatement query = connection.prepareStatement(
                        "SELECT 1 FROM sell_chest_sources WHERE sale_id = ?")) {
                    query.setBytes(1, MoneySql.uuidBytes(active.get().saleId()));
                    try (ResultSet row = query.executeQuery()) {
                        if (row.next()) return Optional.empty();
                    }
                }
            }
            return active;
        } catch (SQLException exception) {
            throw storageFailure("Could not read active sell saga.", exception);
        }
    }

    private Optional<SellSagaSnapshot> findActiveSellByPlayer(UUID playerId)
            throws SQLException {
        UUID saleId;
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT sale_id
                FROM sell_sagas
                WHERE player_uuid = ?
                  AND state IN ('PREPARED', 'ESCROWED', 'RETURN_PENDING', 'MANUAL_HOLD')
                """)) {
            statement.setBytes(1, MoneySql.uuidBytes(playerId));
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return Optional.empty();
                }
                saleId = MoneySql.uuid(result.getBytes(1));
                if (result.next()) {
                    throw new SQLException("Player has multiple active sell sagas.");
                }
            }
        }
        return Optional.ofNullable(findSellById(saleId));
    }

    Optional<SellSagaSnapshot> sellById(UUID saleId) throws MoneyStoreException {
        ensureOpen();
        Objects.requireNonNull(saleId, "saleId");
        try {
            return Optional.ofNullable(findSellById(saleId));
        } catch (SQLException exception) {
            throw storageFailure("Could not read sell saga.", exception);
        }
    }

    List<SellSagaSnapshot> recoverableSells(int limit) throws MoneyStoreException {
        ensureOpen();
        if (limit < 1 || limit > 1000) {
            throw new IllegalArgumentException("Sell recovery limit must be between 1 and 1000.");
        }
        List<UUID> saleIds = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT sale_id
                FROM sell_sagas
                WHERE state IN ('PREPARED', 'ESCROWED', 'RETURN_PENDING', 'MANUAL_HOLD')
                ORDER BY sale_sequence
                LIMIT ?
                """)) {
            statement.setInt(1, limit);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    saleIds.add(MoneySql.uuid(result.getBytes(1)));
                }
            }
        } catch (SQLException exception) {
            throw storageFailure("Could not read recoverable sell sagas.", exception);
        }
        try {
            List<SellSagaSnapshot> resultList = new ArrayList<>(saleIds.size());
            for (UUID saleId : saleIds) {
                resultList.add(Objects.requireNonNull(findSellById(saleId)));
            }
            return List.copyOf(resultList);
        } catch (SQLException exception) {
            throw storageFailure("Could not hydrate recoverable sell sagas.", exception);
        }
    }

    List<CompletedSellReceipt> sellReceipts(UUID playerId, long afterSequence, int limit)
            throws MoneyStoreException {
        ensureOpen();
        if (afterSequence < 0L || limit < 1 || limit > 100) {
            throw new IllegalArgumentException("Invalid completed sell receipt query.");
        }
        List<StoredReceiptRow> rows = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT receipt_sequence, sale_id, receipt_id, money_operation_id,
                       player_uuid, total_cents, item_manifest_sha256,
                       price_catalog_sha256, completed_at_ms, receipt_canonical,
                       receipt_sha256
                FROM sell_receipts
                WHERE player_uuid = ? AND receipt_sequence > ?
                ORDER BY receipt_sequence
                LIMIT ?
                """)) {
            statement.setBytes(1, MoneySql.uuidBytes(playerId));
            statement.setLong(2, afterSequence);
            statement.setInt(3, limit);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    rows.add(storedReceiptRow(result));
                }
            }
        } catch (SQLException | IllegalArgumentException exception) {
            throw storageFailure("Could not read completed sell receipts.", exception);
        }
        try {
            List<CompletedSellReceipt> receipts = new ArrayList<>(rows.size());
            for (StoredReceiptRow row : rows) {
                if (!playerId.equals(row.playerId())) {
                    throw new SQLException("Completed sell receipt player identity mismatch.");
                }
                receipts.add(hydrateReceipt(row));
            }
            return List.copyOf(receipts);
        } catch (SQLException | IllegalArgumentException exception) {
            throw storageFailure("Could not hydrate completed sell receipts.", exception);
        }
    }

    List<CompletedSellReceipt> recentSellReceipts(
            UUID playerId,
            long beforeSequence,
            int limit
    ) throws MoneyStoreException {
        ensureOpen();
        if (beforeSequence < 0L || limit < 1 || limit > 100) {
            throw new IllegalArgumentException("Invalid recent sell receipt query.");
        }
        List<StoredReceiptRow> rows = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT receipt_sequence, sale_id, receipt_id, money_operation_id,
                       player_uuid, total_cents, item_manifest_sha256,
                       price_catalog_sha256, completed_at_ms, receipt_canonical,
                       receipt_sha256
                FROM sell_receipts
                WHERE player_uuid = ?
                  AND (? = 0 OR receipt_sequence < ?)
                ORDER BY receipt_sequence DESC
                LIMIT ?
                """)) {
            statement.setBytes(1, MoneySql.uuidBytes(playerId));
            statement.setLong(2, beforeSequence);
            statement.setLong(3, beforeSequence);
            statement.setInt(4, limit);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    rows.add(storedReceiptRow(result));
                }
            }
        } catch (SQLException | IllegalArgumentException exception) {
            throw storageFailure("Could not read recent sell receipts.", exception);
        }
        try {
            List<CompletedSellReceipt> receipts = new ArrayList<>(rows.size());
            for (StoredReceiptRow row : rows) {
                if (!playerId.equals(row.playerId())) {
                    throw new SQLException("Completed sell receipt player identity mismatch.");
                }
                receipts.add(hydrateReceipt(row));
            }
            return List.copyOf(receipts);
        } catch (SQLException | IllegalArgumentException exception) {
            throw storageFailure("Could not hydrate recent sell receipts.", exception);
        }
    }

    Optional<CompletedSellReceipt> sellReceipt(UUID saleId) throws MoneyStoreException {
        ensureOpen();
        Objects.requireNonNull(saleId, "saleId");
        StoredReceiptRow row;
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT receipt_sequence, receipt_id, money_operation_id, player_uuid,
                       total_cents, item_manifest_sha256, price_catalog_sha256,
                       completed_at_ms, receipt_canonical, receipt_sha256
                FROM sell_receipts
                WHERE sale_id = ?
                """)) {
            statement.setBytes(1, MoneySql.uuidBytes(saleId));
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return Optional.empty();
                }
                row = storedReceiptRow(result, saleId);
                if (result.next()) {
                    throw new SQLException("Sell has multiple completed receipts.");
                }
            }
        } catch (SQLException | IllegalArgumentException exception) {
            throw storageFailure("Could not read completed sell receipt.", exception);
        }
        try {
            return Optional.of(hydrateReceipt(row));
        } catch (SQLException | IllegalArgumentException exception) {
            throw storageFailure("Could not hydrate completed sell receipt.", exception);
        }
    }

    List<CompletedSellOutboxEvent> completedSellOutbox(long afterSequence, int limit)
            throws MoneyStoreException {
        ensureOpen();
        if (afterSequence < 0L || limit < 1 || limit > 100) {
            throw new IllegalArgumentException("Invalid completed sell outbox query.");
        }
        List<StoredOutboxRow> rows = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT outbox.outbox_sequence, outbox.event_id,
                       outbox.sale_id AS outbox_sale_id,
                       outbox.receipt_id AS outbox_receipt_id,
                       outbox.player_uuid AS outbox_player_uuid,
                       outbox.payload_version, outbox.payload_canonical,
                       outbox.payload_sha256, outbox.created_at_ms,
                       receipt.receipt_sequence, receipt.sale_id, receipt.receipt_id,
                       receipt.money_operation_id, receipt.player_uuid,
                       receipt.total_cents, receipt.item_manifest_sha256,
                       receipt.price_catalog_sha256, receipt.completed_at_ms,
                       receipt.receipt_canonical, receipt.receipt_sha256
                FROM sell_outbox outbox
                JOIN sell_receipts receipt ON receipt.receipt_id = outbox.receipt_id
                WHERE outbox.outbox_sequence > ?
                ORDER BY outbox.outbox_sequence
                LIMIT ?
                """)) {
            statement.setLong(1, afterSequence);
            statement.setInt(2, limit);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    rows.add(new StoredOutboxRow(
                            result.getLong("outbox_sequence"),
                            MoneySql.uuid(result.getBytes("event_id")),
                            MoneySql.uuid(result.getBytes("outbox_sale_id")),
                            MoneySql.uuid(result.getBytes("outbox_receipt_id")),
                            MoneySql.uuid(result.getBytes("outbox_player_uuid")),
                            result.getInt("payload_version"),
                            result.getBytes("payload_canonical"),
                            result.getBytes("payload_sha256"),
                            result.getLong("created_at_ms"),
                            storedReceiptRow(result)));
                }
            }
        } catch (SQLException | IllegalArgumentException exception) {
            throw storageFailure("Could not replay completed sell outbox.", exception);
        }
        try {
            List<CompletedSellOutboxEvent> events = new ArrayList<>(rows.size());
            for (StoredOutboxRow row : rows) {
                CompletedSellReceipt receipt = hydrateReceipt(row.receipt());
                SellSagaSnapshot saga =
                        Objects.requireNonNull(findSellById(receipt.saleId()));
                if (!row.eventId().equals(saga.eventId())
                        || !row.saleId().equals(receipt.saleId())
                        || !row.receiptId().equals(receipt.receiptId())
                        || !row.playerId().equals(receipt.playerId())
                        || row.payloadVersion() != 1
                        || row.createdAtMillis()
                        != receipt.completedAt().toEpochMilli()
                        || !MessageDigest.isEqual(
                        row.payloadCanonical(),
                        row.receipt().receiptCanonical())
                        || !MessageDigest.isEqual(
                        row.payloadSha256(),
                        row.receipt().receiptSha256())
                        || !MessageDigest.isEqual(
                        row.payloadSha256(),
                        SellPayloadCodec.sha256(row.payloadCanonical()))) {
                    throw new SQLException(
                            "Completed sell outbox envelope does not match its receipt.");
                }
                events.add(new CompletedSellOutboxEvent(
                        row.sequence(),
                        row.eventId(),
                        receipt));
            }
            return List.copyOf(events);
        } catch (SQLException | IllegalArgumentException exception) {
            throw storageFailure("Could not hydrate completed sell outbox.", exception);
        }
    }

    CompletedSellStreamHead completedSellStreamHead() throws MoneyStoreException {
        ensureOpen();
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT metadata.metadata_value AS database_id,
                       (SELECT COALESCE(MAX(outbox_sequence), 0)
                        FROM sell_outbox) AS high_watermark
                FROM money_audit_metadata metadata
                WHERE metadata.metadata_key = 'database_id'
                """);
             ResultSet result = statement.executeQuery()) {
            if (!result.next()) {
                throw new SQLException("Money database identity is missing.");
            }
            CompletedSellStreamHead head = new CompletedSellStreamHead(
                    result.getString("database_id"),
                    result.getLong("high_watermark"));
            if (result.next()) {
                throw new SQLException("Money database identity is ambiguous.");
            }
            return head;
        } catch (SQLException | IllegalArgumentException exception) {
            throw storageFailure("Could not read completed sell stream head.", exception);
        }
    }

    MoneyTransactionResult apply(
            MoneyTransactionRequest request,
            long routingPermit
    ) throws MoneyStoreException {
        return apply(request, null, routingPermit);
    }

    MoneyTransactionResult applyCompared(
            MoneyTransactionRequest request,
            MoneyAccountSnapshot expected,
            long routingPermit
    ) throws MoneyStoreException {
        return apply(request, Objects.requireNonNull(expected, "expected"), routingPermit);
    }

    private MoneyTransactionResult apply(
            MoneyTransactionRequest request,
            MoneyAccountSnapshot expected,
            long routingPermit
    ) throws MoneyStoreException {
        ensureOpen();
        CanonicalMoneyRequest canonical = payloadCodec.canonicalize(request);
        MoneyTransactionValidator.ValidationResult validation = validator.validate(request);
        if (!routingGate.permitStillValid(routingPermit)) {
            return unavailable(request.transactionId(), MoneyTransactionStatus.ROUTING_CONFLICT, "ROUTING_CONFLICT");
        }

        boolean originalAutoCommit;
        try {
            originalAutoCommit = connection.getAutoCommit();
        } catch (SQLException exception) {
            closeAfterFailure(exception);
            throw new MoneyStoreException(
                    "Could not inspect Money transaction state. " + safeMessage(exception),
                    exception,
                    true);
        }
        if (!originalAutoCommit) {
            SQLException exception =
                    new SQLException("Money connection was left outside auto-commit mode.");
            closeAfterFailure(exception);
            throw new MoneyStoreException(exception.getMessage(), exception, true);
        }
        try {
            connection.setAutoCommit(false);
        } catch (SQLException exception) {
            boolean restored = restoreAutoCommitAfterFailedBegin(exception);
            boolean fatal = fatalSqlFailure(exception) || !restored;
            if (fatal) {
                closeAfterFailure(exception);
            }
            throw new MoneyStoreException(
                    "Could not begin Money transaction. " + safeMessage(exception),
                    exception,
                    fatal);
        }

        boolean committed = false;
        boolean commitAttempted = false;
        try {
            ExistingTransaction existing = findExisting(request.transactionId());
            if (existing != null) {
                MoneyTransactionResult replay = replayExisting(request, canonical, existing);
                insertAttempt(
                        request.transactionId(),
                        canonical.hash(),
                        replay.status().name(),
                        replay.status() != MoneyTransactionStatus.CONFLICTING_IDEMPOTENCY_KEY,
                        replay.failureCode());
                commitAttempted = true;
                commitWithRoutingPermit(routingPermit);
                faultInjector.at(
                        MoneyStoreFaultInjector.FaultPoint.AFTER_DURABLE_COMMIT_BEFORE_ACKNOWLEDGEMENT);
                committed = true;
                return resultAfterCommit(replay, routingPermit);
            }

            long now = Math.max(0L, clock.millis());
            settleBankTaxBeforeHeader(request, now);
            insertTransactionHeader(request, canonical, now);
            insertRequestPostings(request.transactionId(), canonical.postings());
            insertMetadata(request.transactionId(), request.metadata());
            faultInjector.at(MoneyStoreFaultInjector.FaultPoint.AFTER_TRANSACTION_HEADER);

            if (!validation.valid()) {
                MoneyTransactionResult rejected = reject(
                        request.transactionId(),
                        validation.status(),
                        validation.failureCode(),
                        now);
                insertAttempt(
                        request.transactionId(),
                        canonical.hash(),
                        rejected.status().name(),
                        false,
                        rejected.failureCode());
                faultInjector.at(MoneyStoreFaultInjector.FaultPoint.BEFORE_COMMIT);
                commitAttempted = true;
                commitWithRoutingPermit(routingPermit);
                faultInjector.at(
                        MoneyStoreFaultInjector.FaultPoint.AFTER_DURABLE_COMMIT_BEFORE_ACKNOWLEDGEMENT);
                committed = true;
                faultInjector.at(MoneyStoreFaultInjector.FaultPoint.AFTER_COMMIT);
                return resultAfterCommit(rejected, routingPermit);
            }

            LinkedHashMap<String, StoredAccount> accounts = loadAccounts(canonical.postings(), now);
            if (expected != null) {
                StoredAccount compared = accounts.get(
                        new PlayerMoneyAccount(expected.playerId()).stableKey());
                if (compared == null
                        || compared.balanceCents() != expected.balance().cents()
                        || compared.revision() != expected.revision()) {
                    MoneyTransactionResult stale = reject(
                            request.transactionId(),
                            MoneyTransactionStatus.STALE_BALANCE,
                            "STALE_BALANCE",
                            now);
                    insertAttempt(
                            request.transactionId(),
                            canonical.hash(),
                            stale.status().name(),
                            false,
                            stale.failureCode());
                    commitAttempted = true;
                    commitWithRoutingPermit(routingPermit);
                    committed = true;
                    return resultAfterCommit(stale, routingPermit);
                }
            }
            MoneyTransactionResult businessRejection = validateProjectedBalances(
                    request.transactionId(),
                    canonical.postings(),
                    accounts,
                    now);
            if (businessRejection != null) {
                insertAttempt(
                        request.transactionId(),
                        canonical.hash(),
                        businessRejection.status().name(),
                        false,
                        businessRejection.failureCode());
                faultInjector.at(MoneyStoreFaultInjector.FaultPoint.BEFORE_COMMIT);
                commitAttempted = true;
                commitWithRoutingPermit(routingPermit);
                faultInjector.at(
                        MoneyStoreFaultInjector.FaultPoint.AFTER_DURABLE_COMMIT_BEFORE_ACKNOWLEDGEMENT);
                committed = true;
                faultInjector.at(MoneyStoreFaultInjector.FaultPoint.AFTER_COMMIT);
                return resultAfterCommit(businessRejection, routingPermit);
            }

            insertLedgerEntries(request.transactionId(), canonical.postings(), accounts);
            finalizeTransaction(request.transactionId(), MoneyTransactionStatus.APPLIED, "", now);
            insertAttempt(
                    request.transactionId(),
                    canonical.hash(),
                    MoneyTransactionStatus.APPLIED.name(),
                    false,
                    "");
            faultInjector.at(MoneyStoreFaultInjector.FaultPoint.BEFORE_COMMIT);
            commitAttempted = true;
            commitWithRoutingPermit(routingPermit);
            faultInjector.at(
                    MoneyStoreFaultInjector.FaultPoint.AFTER_DURABLE_COMMIT_BEFORE_ACKNOWLEDGEMENT);
            committed = true;
            faultInjector.at(MoneyStoreFaultInjector.FaultPoint.AFTER_COMMIT);
            MoneyTransactionResult applied = new MoneyTransactionResult(
                    request.transactionId(),
                    MoneyTransactionStatus.APPLIED,
                    MoneyTransactionStatus.APPLIED,
                    Instant.ofEpochMilli(now),
                    "");
            return resultAfterCommit(applied, routingPermit);
        } catch (SQLException | RuntimeException exception) {
            if (committed) {
                try {
                    ExistingTransaction stored = findExisting(request.transactionId());
                    if (stored != null && Arrays.equals(stored.payload(), canonical.payload())) {
                        return resultAfterCommit(
                                resultFromStored(request.transactionId(), stored, false),
                                routingPermit);
                    }
                } catch (SQLException resolutionFailure) {
                    exception.addSuppressed(resolutionFailure);
                }
            }
            boolean rollbackSucceeded = rollbackAfterFailure(committed);
            if (exception instanceof CommitCancelledByShutdownException
                    && !committed
                    && rollbackSucceeded) {
                return unavailable(
                        request.transactionId(),
                        MoneyTransactionStatus.SERVICE_CLOSING,
                        "SERVICE_CLOSING");
            }
            if (exception instanceof RoutingInvalidatedException
                    && !committed
                    && rollbackSucceeded) {
                return unavailable(
                        request.transactionId(),
                        MoneyTransactionStatus.ROUTING_CONFLICT,
                        "ROUTING_CONFLICT");
            }
            boolean fatal = commitAttempted || !rollbackSucceeded || fatalSqlFailure(exception);
            throw new MoneyStoreException(
                    committed
                            ? "Money commit succeeded but its result could not be confirmed safely."
                            : commitAttempted
                            ? "Money commit acknowledgement is ambiguous; restart and retry only "
                            + "with the same transaction ID."
                            : "Money transaction rolled back: " + safeMessage(exception),
                    exception,
                    fatal,
                    commitAttempted ? "COMMIT_OUTCOME_UNKNOWN" : "STORAGE_FAILURE");
        } finally {
            try {
                connection.setAutoCommit(originalAutoCommit);
            } catch (SQLException exception) {
                closeAfterFailure(exception);
                throw new MoneyStoreException(
                        committed
                                ? "Money commit completed, but storage could not be returned to a safe state; "
                                + "restart and retry only with the same transaction ID."
                                : "Money storage could not restore its transaction state after rollback.",
                        exception,
                        true,
                        committed ? "COMMIT_OUTCOME_UNKNOWN" : "STORAGE_FAILURE");
            }
        }
    }

    MoneyIntegrityReport reconciliationReport() throws MoneyStoreException {
        ensureOpen();
        try {
            sqliteIntegrityCheck(connection);
            validateSchemaAndHistory(connection);
            MoneyIntegrityReport report = new MoneyIntegrityChecker(
                    connection,
                    payloadCodec,
                    clock).check("RECONCILIATION");
            if (report.healthy()) {
                persistIntegrityHistoryIfOpen(report, "RECONCILIATION");
            }
            this.lastIntegrityReport = report;
            return report;
        } catch (SQLException exception) {
            throw storageFailure("Could not reconcile the Money ledger.", exception);
        }
    }

    synchronized void close() throws SQLException, IOException {
        Throwable failure = null;
        Connection closing = connection;
        connection = null;
        auctionStore = null;
        auctionIntegrityReport = null;
        try {
            if (closing != null && !closing.isClosed()) {
                try (PreparedStatement statement =
                             closing.prepareStatement("PRAGMA wal_checkpoint(TRUNCATE)");
                     ResultSet result = statement.executeQuery()) {
                    if (!result.next() || result.getInt(1) != 0 || result.next()) {
                        throw new SQLException("Money WAL checkpoint could not complete cleanly.");
                    }
                }
            }
        } catch (SQLException | RuntimeException | LinkageError exception) {
            failure = exception;
        } finally {
            if (closing != null) {
                try {
                    closing.close();
                } catch (SQLException | RuntimeException | LinkageError closeFailure) {
                    failure = combine(failure, closeFailure);
                }
            }
            try {
                releaseProcessLock();
            } catch (IOException | RuntimeException | LinkageError lockFailure) {
                failure = combine(failure, lockFailure);
            }
        }
        if (failure instanceof SQLException sqlFailure) {
            throw sqlFailure;
        }
        if (failure instanceof IOException ioFailure) {
            throw ioFailure;
        }
        if (failure instanceof RuntimeException runtimeFailure) {
            throw runtimeFailure;
        }
        if (failure instanceof LinkageError linkageFailure) {
            throw linkageFailure;
        }
    }

    private Throwable combine(Throwable primary, Throwable secondary) {
        if (primary == null) {
            return secondary;
        }
        primary.addSuppressed(secondary);
        return primary;
    }

    private AuctionSqlStore requireAuctionStore() throws SQLException {
        AuctionSqlStore store = auctionStore;
        if (store == null) {
            throw new AuctionIsolationException("Auction storage is unavailable.");
        }
        AuctionIntegrityReport integrity = auctionIntegrityReport;
        if (integrity == null || !integrity.healthy()) {
            throw new AuctionIsolationException(
                    "Auction storage is blocked by failed reconciliation.");
        }
        return store;
    }

    private static AuctionStorageStatus mapAuctionRejection(
            MoneyTransactionStatus status
    ) {
        return switch (status) {
            case INSUFFICIENT_FUNDS -> AuctionStorageStatus.INSUFFICIENT_FUNDS;
            case BALANCE_LIMIT_EXCEEDED -> AuctionStorageStatus.SELLER_BALANCE_LIMIT;
            case CONFLICTING_IDEMPOTENCY_KEY ->
                    AuctionStorageStatus.CONFLICTING_IDEMPOTENCY_KEY;
            default -> AuctionStorageStatus.STORAGE_UNAVAILABLE;
        };
    }

    private static AuctionStorageResult auctionResult(
            UUID subject,
            AuctionStorageStatus status,
            AuctionListingSnapshot listing,
            String failure
    ) {
        return new AuctionStorageResult(
                subject,
                status,
                Optional.ofNullable(listing),
                Optional.empty(),
                failure);
    }

    void interruptActiveOperation() throws SQLException {
        Connection active = connection;
        if (active instanceof org.sqlite.SQLiteConnection sqlite && !sqlite.isClosed()) {
            sqlite.getDatabase().interrupt();
        }
    }

    boolean preventFurtherCommits() {
        return commitGate.close();
    }

    MoneyIntegrityReport lastIntegrityReport() {
        return lastIntegrityReport;
    }

    private boolean preparePathsAndLock() throws IOException {
        if (!databasePath.startsWith(dataRoot)
                || !backupDirectory.startsWith(dataRoot)
                || databasePath.toString().startsWith("\\\\")
                || dataRoot.toString().startsWith("\\\\")) {
            throw new IOException("Money database paths must remain on local storage under ShotzokCore.");
        }
        if (Files.isSymbolicLink(dataRoot)
                || !Files.isDirectory(dataRoot, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("ShotzokCore's Money data root is not a safe local directory.");
        }
        Path realRoot = dataRoot.toRealPath();
        if (realRoot.toString().startsWith("\\\\")) {
            throw new IOException("ShotzokCore's Money data root must not resolve to network storage.");
        }
        createSafeSubdirectories(databasePath.getParent(), realRoot);
        createSafeSubdirectories(backupDirectory, realRoot);
        if (!databasePath.getParent().toRealPath().startsWith(realRoot)
                || !backupDirectory.toRealPath().startsWith(realRoot)) {
            throw new IOException("Money database path is redirected outside ShotzokCore.");
        }

        boolean exists = Files.exists(databasePath, LinkOption.NOFOLLOW_LINKS);
        if (exists) {
            if (Files.isSymbolicLink(databasePath)
                    || !Files.isRegularFile(databasePath, LinkOption.NOFOLLOW_LINKS)
                    || Files.size(databasePath) == 0L) {
                throw new IOException("Existing Money database is empty or not a safe regular file.");
            }
        }

        Path lockPath = databasePath.resolveSibling(databasePath.getFileName() + ".lock");
        if (Files.exists(lockPath, LinkOption.NOFOLLOW_LINKS)
                && (Files.isSymbolicLink(lockPath)
                || !Files.isRegularFile(lockPath, LinkOption.NOFOLLOW_LINKS))) {
            throw new IOException("Money database process-lock path is not a safe regular file.");
        }
        lockChannel = FileChannel.open(
                lockPath,
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE);
        try {
            processLock = lockChannel.tryLock();
        } catch (OverlappingFileLockException exception) {
            processLock = null;
        }
        if (processLock == null) {
            throw new IOException("Money database is already owned by another process.");
        }
        return !exists;
    }

    private void createSafeSubdirectories(Path target, Path realRoot) throws IOException {
        Path current = dataRoot;
        for (Path segment : dataRoot.relativize(target)) {
            current = current.resolve(segment);
            if (Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
                if (Files.isSymbolicLink(current)
                        || !Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("Money storage directory path is unsafe.");
                }
            } else {
                Files.createDirectory(current);
            }
            if (!current.toRealPath().startsWith(realRoot)) {
                throw new IOException("Money storage directory escaped ShotzokCore.");
            }
        }
    }

    private Connection openConnection(boolean newDatabase) throws SQLException {
        SQLiteConfig sqlite = new SQLiteConfig();
        sqlite.setOpenMode(SQLiteOpenMode.READWRITE);
        if (newDatabase) {
            sqlite.setOpenMode(SQLiteOpenMode.CREATE);
        } else {
            sqlite.resetOpenMode(SQLiteOpenMode.CREATE);
        }
        sqlite.enforceForeignKeys(true);
        sqlite.setBusyTimeout(config.busyTimeoutMillis());
        sqlite.setSharedCache(false);
        sqlite.setTransactionMode(SQLiteConfig.TransactionMode.IMMEDIATE);

        Connection opened = DriverManager.getConnection(
                "jdbc:sqlite:" + databasePath,
                sqlite.toProperties());
        try {
            MoneySql.execute(opened, "PRAGMA trusted_schema = OFF");
            if (!newDatabase
                    && (MoneySql.queryInt(opened, "PRAGMA application_id") != MoneySchema.APPLICATION_ID
                    || MoneySql.queryInt(opened, "PRAGMA user_version") < 1
                    || MoneySql.queryInt(opened, "PRAGMA user_version") > MoneySchema.LATEST_VERSION)) {
                throw new SQLException(
                        "Money database identity changed between read-only preflight and read-write open.");
            }
            MoneySql.execute(opened, "PRAGMA journal_mode = WAL");
            MoneySql.execute(opened, "PRAGMA synchronous = FULL");
            MoneySql.execute(opened, "PRAGMA fullfsync = ON");
            MoneySql.execute(opened, "PRAGMA recursive_triggers = ON");
            MoneySql.execute(opened, "PRAGMA wal_autocheckpoint = 1000");
            verifyPragmas(opened);
            return opened;
        } catch (SQLException | RuntimeException | LinkageError exception) {
            try {
                opened.close();
            } catch (SQLException | RuntimeException | LinkageError closeFailure) {
                exception.addSuppressed(closeFailure);
            }
            throw exception;
        }
    }

    private void preflightExistingDatabase() throws SQLException {
        SQLiteConfig sqlite = new SQLiteConfig();
        sqlite.setReadOnly(true);
        sqlite.setOpenMode(SQLiteOpenMode.READONLY);
        sqlite.setBusyTimeout(config.busyTimeoutMillis());
        sqlite.setSharedCache(false);

        try (Connection preflight = DriverManager.getConnection(
                "jdbc:sqlite:" + databasePath,
                sqlite.toProperties())) {
            MoneySql.execute(preflight, "PRAGMA trusted_schema = OFF");
            int applicationId = MoneySql.queryInt(preflight, "PRAGMA application_id");
            if (applicationId != MoneySchema.APPLICATION_ID) {
                throw new SQLException(
                        "Existing Money database has an unknown or missing application ID.");
            }
            int currentVersion = MoneySql.queryInt(preflight, "PRAGMA user_version");
            if (currentVersion < 1 || currentVersion > MoneySchema.LATEST_VERSION) {
                throw new SQLException("Existing Money database has an unsupported schema version.");
            }
            sqliteIntegrityCheck(preflight);
            MoneySchemaMigrator.verifyMigrationHistory(
                    preflight,
                    MoneySchema.migrations(),
                    currentVersion);
            MoneySchemaValidator.validate(
                    preflight,
                    MoneySchema.migrations(),
                    currentVersion);
        }
    }

    private void verifyPragmas(Connection opened) throws SQLException {
        if (MoneySql.queryInt(opened, "PRAGMA foreign_keys") != 1) {
            throw new SQLException("SQLite foreign keys are not enabled.");
        }
        if (MoneySql.queryInt(opened, "PRAGMA synchronous") != 2) {
            throw new SQLException("SQLite synchronous mode is not FULL.");
        }
        if (MoneySql.queryInt(opened, "PRAGMA busy_timeout") != config.busyTimeoutMillis()) {
            throw new SQLException("SQLite busy timeout does not match configuration.");
        }
        if (MoneySql.queryInt(opened, "PRAGMA trusted_schema") != 0) {
            throw new SQLException("SQLite trusted schema execution was not disabled.");
        }
        String journal = MoneySql.queryString(opened, "PRAGMA journal_mode");
        if (!"wal".equalsIgnoreCase(journal)) {
            throw new SQLException("SQLite WAL mode is required but unavailable.");
        }
    }

    private void sqliteIntegrityCheck(Connection opened) throws SQLException {
        String pragma = config.integrityMode() == MoneyIntegrityMode.FULL
                ? "PRAGMA integrity_check"
                : "PRAGMA quick_check";
        try (PreparedStatement statement = opened.prepareStatement(pragma);
             ResultSet result = statement.executeQuery()) {
            boolean found = false;
            while (result.next()) {
                found = true;
                if (!"ok".equalsIgnoreCase(result.getString(1))) {
                    throw new SQLException("SQLite reported database corruption.");
                }
            }
            if (!found) {
                throw new SQLException("SQLite integrity check returned no result.");
            }
        }
    }

    private void validateSchemaAndHistory(Connection opened) throws SQLException {
        if (MoneySql.queryInt(opened, "PRAGMA application_id") != MoneySchema.APPLICATION_ID
                || MoneySql.queryInt(opened, "PRAGMA user_version") != MoneySchema.LATEST_VERSION) {
            throw new SQLException("Money schema identity or version changed unexpectedly.");
        }
        MoneySchemaMigrator.verifyMigrationHistory(
                opened,
                MoneySchema.migrations(),
                MoneySchema.LATEST_VERSION);
        MoneySchemaValidator.validate(
                opened,
                MoneySchema.migrations(),
                MoneySchema.LATEST_VERSION);
    }

    private ExistingTransaction findExisting(UUID operationId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT payload_hash, payload_canonical, state, result_code, failure_code, decided_at_ms
                FROM money_transactions
                WHERE operation_id = ?
                """)) {
            statement.setBytes(1, MoneySql.uuidBytes(operationId));
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return null;
                }
                ExistingTransaction stored = new ExistingTransaction(
                        result.getBytes("payload_hash"),
                        result.getBytes("payload_canonical"),
                        result.getString("state"),
                        result.getString("result_code"),
                        result.getString("failure_code"),
                        result.getLong("decided_at_ms"));
                if (result.next()) {
                    throw new SQLException("Duplicate Money operation ID detected.");
                }
                return stored;
            }
        }
    }

    private MoneyTransactionResult replayExisting(
            MoneyTransactionRequest request,
            CanonicalMoneyRequest canonical,
            ExistingTransaction existing
    ) throws SQLException {
        validateExistingTransaction(existing);
        if (!Arrays.equals(existing.payload(), canonical.payload())) {
            logger.warning("SECURITY: conflicting Money idempotency payload for transaction "
                    + request.transactionId() + "; no balance changed.");
            return new MoneyTransactionResult(
                    request.transactionId(),
                    MoneyTransactionStatus.CONFLICTING_IDEMPOTENCY_KEY,
                    MoneyTransactionStatus.CONFLICTING_IDEMPOTENCY_KEY,
                    Instant.ofEpochMilli(Math.max(0L, clock.millis())),
                    "IDEMPOTENCY_PAYLOAD_CONFLICT");
        }
        return resultFromStored(request.transactionId(), existing, true);
    }

    private MoneyTransactionResult resultFromStored(
            UUID operationId,
            ExistingTransaction existing,
            boolean duplicate
    ) throws SQLException {
        validateExistingTransaction(existing);
        final MoneyTransactionStatus original;
        try {
            original = MoneyTransactionStatus.valueOf(existing.resultCode());
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw new SQLException("Stored Money transaction has an unknown result.", exception);
        }
        MoneyTransactionStatus status = duplicate && original == MoneyTransactionStatus.APPLIED
                ? MoneyTransactionStatus.ALREADY_APPLIED
                : original;
        return new MoneyTransactionResult(
                operationId,
                status,
                original,
                Instant.ofEpochMilli(existing.decidedAtMillis()),
                existing.failureCode());
    }

    private void validateExistingTransaction(ExistingTransaction existing) throws SQLException {
        if (existing.payload() == null
                || existing.payloadHash() == null
                || !Arrays.equals(existing.payloadHash(), payloadCodec.hash(existing.payload()))
                || existing.decidedAtMillis() < 0L) {
            throw new SQLException("Stored Money transaction payload is corrupt.");
        }
        MoneyTransactionStatus result;
        try {
            result = MoneyTransactionStatus.valueOf(existing.resultCode());
        } catch (IllegalArgumentException | NullPointerException exception) {
            throw new SQLException("Stored Money transaction result is corrupt.", exception);
        }
        if (("POSTED".equals(existing.state()) && result != MoneyTransactionStatus.APPLIED)
                || ("REJECTED".equals(existing.state())
                && (result == MoneyTransactionStatus.APPLIED
                || result == MoneyTransactionStatus.ALREADY_APPLIED
                || result == MoneyTransactionStatus.CONFLICTING_IDEMPOTENCY_KEY
                || result == MoneyTransactionStatus.ROUTING_CONFLICT
                || result == MoneyTransactionStatus.STORAGE_UNAVAILABLE
                || result == MoneyTransactionStatus.SERVICE_CLOSING))
                || (!"POSTED".equals(existing.state()) && !"REJECTED".equals(existing.state()))
                || ("REJECTED".equals(existing.state())
                && (existing.failureCode() == null || existing.failureCode().isBlank()))) {
            throw new SQLException("Stored Money transaction terminal state is corrupt.");
        }
    }

    private void insertTransactionHeader(
            MoneyTransactionRequest request,
            CanonicalMoneyRequest canonical,
            long now
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                INSERT INTO money_transactions(
                    operation_id, payload_hash, payload_canonical, operation_type, reason_code,
                    state, expected_entry_count, metadata_count, created_at_ms
                ) VALUES (?, ?, ?, ?, ?, 'BUILDING', ?, ?, ?)
                """)) {
            statement.setBytes(1, MoneySql.uuidBytes(request.transactionId()));
            statement.setBytes(2, canonical.hash());
            statement.setBytes(3, canonical.payload());
            statement.setString(4, request.operationType().name());
            statement.setString(5, request.reason().name());
            statement.setInt(6, canonical.postings().size());
            statement.setInt(7, request.metadata().asMap().size());
            statement.setLong(8, now);
            requireSingleUpdate(statement, "insert Money transaction header");
        }
    }

    private void insertRequestPostings(
            UUID operationId,
            List<LedgerPosting> postings
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                INSERT INTO money_transaction_requests(
                    operation_id, ordinal, account_key, kind, player_uuid, system_code,
                    direction, amount_cents
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            for (int ordinal = 0; ordinal < postings.size(); ordinal++) {
                LedgerPosting posting = postings.get(ordinal);
                statement.setBytes(1, MoneySql.uuidBytes(operationId));
                statement.setInt(2, ordinal);
                statement.setString(3, posting.account().stableKey());
                if (posting.account() instanceof PlayerMoneyAccount player) {
                    statement.setString(4, "PLAYER");
                    statement.setBytes(5, MoneySql.uuidBytes(player.playerId()));
                    statement.setNull(6, java.sql.Types.VARCHAR);
                } else if (posting.account() instanceof MoneySystemAccount system) {
                    statement.setString(4, "SYSTEM");
                    statement.setNull(5, java.sql.Types.BLOB);
                    statement.setString(6, system.id());
                } else {
                    throw new SQLException("Unknown Money account reference type.");
                }
                statement.setString(7, posting.direction().name());
                statement.setLong(8, posting.amount().cents());
                statement.addBatch();
            }
            int[] results = statement.executeBatch();
            if (results.length != postings.size()) {
                throw new SQLException("Could not persist every immutable Money request posting.");
            }
            for (int result : results) {
                if (result != 1 && result != Statement.SUCCESS_NO_INFO) {
                    throw new SQLException("Could not persist immutable Money request posting.");
                }
            }
        }
    }

    private void insertMetadata(UUID operationId, MoneyMetadata metadata) throws SQLException {
        if (metadata.isEmpty()) {
            return;
        }
        try (PreparedStatement statement = connection.prepareStatement(
                """
                INSERT INTO money_transaction_metadata(operation_id, metadata_key, metadata_value)
                VALUES (?, ?, ?)
                """)) {
            for (Map.Entry<String, String> entry : metadata.asMap().entrySet()) {
                statement.setBytes(1, MoneySql.uuidBytes(operationId));
                statement.setString(2, entry.getKey());
                statement.setString(3, entry.getValue());
                statement.addBatch();
            }
            int[] results = statement.executeBatch();
            if (results.length != metadata.asMap().size()) {
                throw new SQLException("Could not persist every Money metadata entry.");
            }
        }
    }

    /**
     * Collects any bank tax due from the players in {@code request} before its transaction
     * header is written. Collection posts its own ledger transaction; doing it after the outer
     * header would give the tax a later sequence number than the outer transaction while its
     * ledger entries land first, which the integrity replay then reports as corruption.
     */
    private void settleBankTaxBeforeHeader(MoneyTransactionRequest request, long now)
            throws SQLException {
        if (bankTaxStore == null || bankTaxStore.collecting()
                || !validator.validate(request).valid()) {
            return;
        }
        for (LedgerPosting posting : request.postings()) {
            if (posting.account() instanceof PlayerMoneyAccount player) {
                bankTaxStore.touch(player.playerId(), now);
            }
        }
    }

    private LinkedHashMap<String, StoredAccount> loadAccounts(
            List<LedgerPosting> postings,
            long now
    ) throws SQLException {
        LinkedHashMap<String, StoredAccount> accounts = new LinkedHashMap<>();
        for (LedgerPosting posting : postings) {
            StoredAccount account = findAccount(posting.account());
            if (account == null) {
                if (!(posting.account() instanceof PlayerMoneyAccount player)) {
                    throw new SQLException("Required Money system account is missing.");
                }
                createPlayerAccount(player, now);
                account = findAccount(player);
            }
            if (account == null) {
                throw new SQLException("Could not resolve Money account.");
            }
            validateStoredIdentity(posting.account(), account);
            accounts.put(posting.account().stableKey(), account);
        }
        return accounts;
    }

    private StoredAccount findAccount(MoneyAccountRef reference) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT account.account_id, account.account_key, account.kind,
                       account.player_uuid, account.system_code, account.system_policy,
                       account.state, projection.balance_cents, projection.revision
                FROM money_accounts account
                JOIN money_balance_projection projection ON projection.account_id = account.account_id
                WHERE account.account_key = ?
                """)) {
            statement.setString(1, reference.stableKey());
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return null;
                }
                StoredAccount account = new StoredAccount(
                        result.getLong("account_id"),
                        result.getString("account_key"),
                        result.getString("kind"),
                        result.getBytes("player_uuid"),
                        result.getString("system_code"),
                        result.getString("system_policy"),
                        result.getString("state"),
                        result.getLong("balance_cents"),
                        result.getLong("revision"));
                if (result.next()) {
                    throw new SQLException("Duplicate Money account identity.");
                }
                return account;
            }
        }
    }

    private void createPlayerAccount(PlayerMoneyAccount player, long now) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                INSERT INTO money_accounts(account_key, kind, player_uuid, created_at_ms)
                VALUES (?, 'PLAYER', ?, ?)
                """)) {
            statement.setString(1, player.stableKey());
            statement.setBytes(2, MoneySql.uuidBytes(player.playerId()));
            statement.setLong(3, now);
            requireSingleUpdate(statement, "create player Money account");
        }
        try (PreparedStatement statement = connection.prepareStatement(
                """
                INSERT INTO money_balance_projection(account_id, balance_cents, revision, updated_at_ms)
                SELECT account_id, 0, 0, ?
                FROM money_accounts
                WHERE account_key = ?
                """)) {
            statement.setLong(1, now);
            statement.setString(2, player.stableKey());
            requireSingleUpdate(statement, "create player Money projection");
        }
    }

    private void validateStoredIdentity(
            MoneyAccountRef reference,
            StoredAccount stored
    ) throws SQLException {
        if (!reference.stableKey().equals(stored.accountKey())) {
            throw new SQLException("Money account key mismatch.");
        }
        if (reference instanceof PlayerMoneyAccount player) {
            if (!"PLAYER".equals(stored.kind())
                    || !player.playerId().equals(MoneySql.uuid(stored.playerUuid()))
                    || stored.systemCode() != null
                    || stored.systemPolicy() != null) {
                throw new SQLException("Player Money account identity mismatch.");
            }
        } else if (reference instanceof MoneySystemAccount system) {
            if (!"SYSTEM".equals(stored.kind())
                    || !system.id().equals(stored.systemCode())
                    || !system.policy().name().equals(stored.systemPolicy())
                    || stored.playerUuid() != null) {
                throw new SQLException("System Money account identity mismatch.");
            }
        }
    }

    private MoneyTransactionResult validateProjectedBalances(
            UUID operationId,
            List<LedgerPosting> postings,
            Map<String, StoredAccount> accounts,
            long now
    ) throws SQLException {
        for (LedgerPosting posting : postings) {
            StoredAccount account = accounts.get(posting.account().stableKey());
            if (!"ACTIVE".equals(account.state())) {
                return reject(operationId, MoneyTransactionStatus.ACCOUNT_BLOCKED, "ACCOUNT_BLOCKED", now);
            }
            final long projected;
            try {
                projected = posting.direction().apply(account.balanceCents(), posting.amount().cents());
            } catch (ArithmeticException exception) {
                return reject(
                        operationId,
                        MoneyTransactionStatus.BALANCE_LIMIT_EXCEEDED,
                        "BALANCE_OVERFLOW",
                        now);
            }
            if (posting.account() instanceof PlayerMoneyAccount) {
                if (projected < 0L) {
                    return reject(
                            operationId,
                            MoneyTransactionStatus.INSUFFICIENT_FUNDS,
                            "INSUFFICIENT_FUNDS",
                            now);
                }
                if (posting.direction() == LedgerDirection.DEBIT && bankTaxStore != null
                        && projected < bankTaxStore.reserved(
                                ((PlayerMoneyAccount) posting.account()).playerId(), account.balanceCents())) {
                    return reject(operationId, MoneyTransactionStatus.INSUFFICIENT_FUNDS,
                            "BANK_TAX_RESERVED", now);
                }
                if (posting.direction() == LedgerDirection.CREDIT
                        && projected > config.maximumBalance().cents() - (cashStore == null ? 0
                        : cashStore.reservedIncoming(((PlayerMoneyAccount) posting.account()).playerId(), operationId))) {
                    return reject(
                            operationId,
                            MoneyTransactionStatus.BALANCE_LIMIT_EXCEEDED,
                            "PLAYER_BALANCE_LIMIT",
                            now);
                }
            } else if (projected < -MoneyAmount.HARD_MAX_CENTS
                    || projected > MoneyAmount.HARD_MAX_CENTS) {
                return reject(
                        operationId,
                        MoneyTransactionStatus.BALANCE_LIMIT_EXCEEDED,
                        "SYSTEM_BALANCE_LIMIT",
                        now);
            }
        }
        return null;
    }

    private void insertLedgerEntries(
            UUID operationId,
            List<LedgerPosting> postings,
            Map<String, StoredAccount> accounts
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                INSERT INTO money_ledger_entries(
                    operation_id, ordinal, account_id, delta_cents, balance_after_cents
                ) VALUES (?, ?, ?, ?, ?)
                """)) {
            for (int ordinal = 0; ordinal < postings.size(); ordinal++) {
                LedgerPosting posting = postings.get(ordinal);
                StoredAccount account = accounts.get(posting.account().stableKey());
                long delta = posting.direction() == LedgerDirection.CREDIT
                        ? posting.amount().cents()
                        : Math.negateExact(posting.amount().cents());
                long projected = Math.addExact(account.balanceCents(), delta);
                statement.setBytes(1, MoneySql.uuidBytes(operationId));
                statement.setInt(2, ordinal);
                statement.setLong(3, account.accountId());
                statement.setLong(4, delta);
                statement.setLong(5, projected);
                requireSingleUpdate(statement, "insert Money ledger entry");
                if (ordinal == 0) {
                    faultInjector.at(MoneyStoreFaultInjector.FaultPoint.AFTER_FIRST_LEDGER_ENTRY);
                }
            }
        }
    }

    private MoneyTransactionResult reject(
            UUID operationId,
            MoneyTransactionStatus status,
            String failureCode,
            long now
    ) throws SQLException {
        finalizeTransaction(operationId, status, failureCode, now);
        return new MoneyTransactionResult(
                operationId,
                status,
                status,
                Instant.ofEpochMilli(now),
                failureCode);
    }

    private void finalizeTransaction(
            UUID operationId,
            MoneyTransactionStatus status,
            String failureCode,
            long now
    ) throws SQLException {
        String state = status == MoneyTransactionStatus.APPLIED ? "POSTED" : "REJECTED";
        try (PreparedStatement statement = connection.prepareStatement(
                """
                UPDATE money_transactions
                SET state = ?, result_code = ?, failure_code = ?, failure_detail = ?, decided_at_ms = ?
                WHERE operation_id = ? AND state = 'BUILDING'
                """)) {
            statement.setString(1, state);
            statement.setString(2, status.name());
            if (failureCode == null || failureCode.isBlank()) {
                statement.setNull(3, java.sql.Types.VARCHAR);
                statement.setNull(4, java.sql.Types.VARCHAR);
            } else {
                statement.setString(3, failureCode);
                statement.setString(4, failureCode);
            }
            statement.setLong(5, now);
            statement.setBytes(6, MoneySql.uuidBytes(operationId));
            requireSingleUpdate(statement, "finalize Money transaction");
        }
    }

    private void insertAttempt(
            UUID operationId,
            byte[] payloadHash,
            String resultCode,
            boolean matchedExisting,
            String failureCode
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                INSERT INTO money_transaction_attempts(
                    operation_id, attempted_at_ms, payload_hash, result_code,
                    matched_existing, failure_code
                ) VALUES (?, ?, ?, ?, ?, ?)
                """)) {
            statement.setBytes(1, MoneySql.uuidBytes(operationId));
            statement.setLong(2, Math.max(0L, clock.millis()));
            statement.setBytes(3, payloadHash);
            statement.setString(4, resultCode);
            statement.setInt(5, matchedExisting ? 1 : 0);
            if (failureCode == null || failureCode.isBlank()) {
                statement.setNull(6, java.sql.Types.VARCHAR);
            } else {
                statement.setString(6, failureCode);
            }
            requireSingleUpdate(statement, "insert Money transaction attempt");
        }
    }

    private void insertSellSaga(SellPreparedSale sale, long now) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                INSERT INTO sell_sagas(
                    sale_id, receipt_id, event_id, money_operation_id, player_uuid,
                    request_sha256, item_manifest_sha256, price_catalog_sha256,
                    item_count, total_quantity, total_cents, state, revision,
                    created_at_ms
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'PREPARED', 0, ?)
                """)) {
            statement.setBytes(1, MoneySql.uuidBytes(sale.saleId()));
            statement.setBytes(2, MoneySql.uuidBytes(sale.receiptId()));
            statement.setBytes(3, MoneySql.uuidBytes(sale.eventId()));
            statement.setBytes(4, MoneySql.uuidBytes(sale.moneyOperationId()));
            statement.setBytes(5, MoneySql.uuidBytes(sale.playerId()));
            statement.setBytes(6, sale.requestSha256());
            statement.setBytes(7, sale.itemManifestSha256());
            statement.setString(8, sale.priceCatalogFingerprint());
            statement.setInt(9, sale.items().size());
            statement.setInt(10, sale.totalQuantity());
            statement.setLong(11, sale.total().cents());
            statement.setLong(12, now);
            requireSingleUpdate(statement, "create sell saga");
        }
    }

    private void insertSellItems(SellPreparedSale sale) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                INSERT INTO sell_escrow_items(
                    sale_id, ordinal, display_slot, source_slot, material_key,
                    quantity, serialization_version, item_bytes, item_sha256,
                    unit_price_cents, line_total_cents
                ) VALUES (?, ?, ?, ?, ?, ?, 1, ?, ?, ?, ?)
                """)) {
            for (SellPreparedItem item : sale.items()) {
                statement.setBytes(1, MoneySql.uuidBytes(sale.saleId()));
                statement.setInt(2, item.ordinal());
                statement.setInt(3, item.displaySlot());
                if (item.hasPlayerSourceSlot()) {
                    statement.setInt(4, item.sourceSlot());
                } else {
                    statement.setNull(4, java.sql.Types.INTEGER);
                }
                statement.setString(5, item.material().getKey().toString());
                statement.setInt(6, item.quantity());
                statement.setBytes(7, item.itemBytes());
                statement.setBytes(8, item.itemSha256());
                statement.setLong(9, item.unitPrice().cents());
                statement.setLong(10, item.lineTotal().cents());
                statement.addBatch();
            }
            int[] results = statement.executeBatch();
            if (results.length != sale.items().size()) {
                throw new SQLException("Could not persist every sell escrow item.");
            }
            for (int result : results) {
                if (result != 1 && result != Statement.SUCCESS_NO_INFO) {
                    throw new SQLException("Could not persist a sell escrow item.");
                }
            }
        }
    }

    private void insertSellTransition(
            UUID saleId,
            int revision,
            SellSagaState from,
            SellSagaState to,
            String cause,
            byte[] proof,
            long now
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                INSERT INTO sell_saga_transitions(
                    sale_id, revision, from_state, to_state, cause_code,
                    proof_sha256, happened_at_ms
                ) VALUES (?, ?, ?, ?, ?, ?, ?)
                """)) {
            statement.setBytes(1, MoneySql.uuidBytes(saleId));
            statement.setInt(2, revision);
            if (from == null) {
                statement.setNull(3, java.sql.Types.VARCHAR);
            } else {
                statement.setString(3, from.name());
            }
            statement.setString(4, to.name());
            statement.setString(5, cause);
            if (proof == null) {
                statement.setNull(6, java.sql.Types.BLOB);
            } else {
                statement.setBytes(6, proof);
            }
            statement.setLong(7, now);
            requireSingleUpdate(statement, "record sell saga transition");
        }
    }

    private void insertSellAttempt(
            UUID saleId,
            byte[] requestHash,
            SellStorageStatus result,
            boolean matchedExisting,
            String failureCode,
            long now
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                INSERT INTO sell_saga_attempts(
                    sale_id, attempted_at_ms, request_sha256, result_code,
                    matched_existing, failure_code
                ) VALUES (?, ?, ?, ?, ?, ?)
                """)) {
            statement.setBytes(1, MoneySql.uuidBytes(saleId));
            statement.setLong(2, now);
            statement.setBytes(3, requestHash);
            statement.setString(4, result.name());
            statement.setInt(5, matchedExisting ? 1 : 0);
            if (failureCode == null || failureCode.isBlank()) {
                statement.setNull(6, java.sql.Types.VARCHAR);
            } else {
                statement.setString(6, failureCode);
            }
            requireSingleUpdate(statement, "record sell attempt");
        }
    }

    private SellSagaSnapshot findSellById(UUID saleId) throws SQLException {
        StoredSellRow row;
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT sale_id, receipt_id, event_id, money_operation_id,
                       player_uuid, state, revision,
                       price_catalog_sha256, request_sha256, item_manifest_sha256,
                       total_cents, created_at_ms, failure_code
                FROM sell_sagas
                WHERE sale_id = ?
                """)) {
            statement.setBytes(1, MoneySql.uuidBytes(saleId));
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return null;
                }
                if (!saleId.equals(MoneySql.uuid(result.getBytes("sale_id")))
                        || !saleId.equals(MoneySql.uuid(
                        result.getBytes("money_operation_id")))) {
                    throw new SQLException("Sell saga identity does not match its Money operation.");
                }
                row = new StoredSellRow(
                        MoneySql.uuid(result.getBytes("receipt_id")),
                        MoneySql.uuid(result.getBytes("event_id")),
                        MoneySql.uuid(result.getBytes("player_uuid")),
                        SellSagaState.valueOf(result.getString("state")),
                        result.getInt("revision"),
                        result.getString("price_catalog_sha256"),
                        result.getBytes("request_sha256"),
                        result.getBytes("item_manifest_sha256"),
                        result.getLong("total_cents"),
                        result.getLong("created_at_ms"),
                        result.getString("failure_code"));
                if (result.next()) {
                    throw new SQLException("Duplicate sell saga ID.");
                }
            }
        }
        List<SellPreparedItem> items = loadSellItems(saleId);
        SellPreparedSale reconstructed;
        try {
            reconstructed = new SellPreparedSale(
                    saleId,
                    row.receiptId(),
                    row.eventId(),
                    row.playerId(),
                    row.priceCatalogFingerprint(),
                    items);
        } catch (IllegalArgumentException | ArithmeticException exception) {
            throw new SQLException("Stored sell saga cannot be reconstructed.", exception);
        }
        if (row.totalCents() != reconstructed.total().cents()
                || !MessageDigest.isEqual(
                row.requestSha256(),
                reconstructed.requestSha256())
                || !MessageDigest.isEqual(
                row.itemManifestSha256(),
                reconstructed.itemManifestSha256())) {
            throw new SQLException("Stored sell saga immutable payload is inconsistent.");
        }
        return new SellSagaSnapshot(
                saleId,
                row.receiptId(),
                row.eventId(),
                row.playerId(),
                row.state(),
                row.revision(),
                row.priceCatalogFingerprint(),
                row.requestSha256(),
                row.itemManifestSha256(),
                MoneyAmount.ofCents(row.totalCents()),
                items,
                Instant.ofEpochMilli(row.createdAtMillis()),
                row.failureCode());
    }

    private List<SellPreparedItem> loadSellItems(UUID saleId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT ordinal, display_slot, source_slot, material_key, quantity,
                       item_bytes, item_sha256, unit_price_cents, line_total_cents
                FROM sell_escrow_items
                WHERE sale_id = ?
                ORDER BY ordinal
                """)) {
            statement.setBytes(1, MoneySql.uuidBytes(saleId));
            List<SellPreparedItem> items = new ArrayList<>();
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    org.bukkit.Material material = org.bukkit.Material.matchMaterial(
                            result.getString("material_key"));
                    if (material == null) {
                        throw new SQLException("Stored sell material is unknown.");
                    }
                    items.add(new SellPreparedItem(
                            result.getInt("ordinal"),
                            result.getInt("display_slot"),
                            MoneySql.sellSourceSlot(result),
                            material,
                            result.getInt("quantity"),
                            result.getBytes("item_bytes"),
                            result.getBytes("item_sha256"),
                            MoneyAmount.ofCents(result.getLong("unit_price_cents")),
                            MoneyAmount.ofCents(result.getLong("line_total_cents"))));
                }
            }
            return List.copyOf(items);
        } catch (IllegalArgumentException | ArithmeticException exception) {
            throw new SQLException("Stored sell item is invalid.", exception);
        }
    }

    private long verifyExactSellMoneyProof(SellSagaSnapshot saga) throws SQLException {
        long decidedAt;
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT decided_at_ms
                FROM money_transactions
                WHERE operation_id = ?
                  AND operation_type = 'CREDIT_FROM_SYSTEM'
                  AND reason_code = 'SELL'
                  AND state = 'POSTED'
                  AND result_code = 'APPLIED'
                """)) {
            statement.setBytes(1, MoneySql.uuidBytes(saga.saleId()));
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    throw new SQLException("Sell Money operation is not durably applied.");
                }
                decidedAt = result.getLong(1);
                if (result.wasNull() || result.next()) {
                    throw new SQLException("Sell Money operation proof is ambiguous.");
                }
            }
        }
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT
                    COUNT(*) AS total_count,
                    SUM(CASE WHEN kind = 'SYSTEM' AND system_code = 'sell_source'
                              AND player_uuid IS NULL AND direction = 'DEBIT'
                              AND amount_cents = ? THEN 1 ELSE 0 END) AS source_count,
                    SUM(CASE WHEN kind = 'PLAYER' AND player_uuid = ?
                              AND system_code IS NULL AND direction = 'CREDIT'
                              AND amount_cents = ? THEN 1 ELSE 0 END) AS player_count
                FROM money_transaction_requests
                WHERE operation_id = ?
                """)) {
            statement.setLong(1, saga.total().cents());
            statement.setBytes(2, MoneySql.uuidBytes(saga.playerId()));
            statement.setLong(3, saga.total().cents());
            statement.setBytes(4, MoneySql.uuidBytes(saga.saleId()));
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()
                        || result.getInt("total_count") != 2
                        || result.getInt("source_count") != 1
                        || result.getInt("player_count") != 1
                        || result.next()) {
                    throw new SQLException("Sell Money request does not match the immutable saga.");
                }
            }
        }
        try (PreparedStatement statement = connection.prepareStatement(
                """
                SELECT
                    COUNT(*) AS total_count,
                    SUM(CASE WHEN account.kind = 'SYSTEM'
                              AND account.system_code = 'sell_source'
                              AND entry.delta_cents = ? THEN 1 ELSE 0 END) AS source_count,
                    SUM(CASE WHEN account.kind = 'PLAYER'
                              AND account.player_uuid = ?
                              AND entry.delta_cents = ? THEN 1 ELSE 0 END) AS player_count
                FROM money_ledger_entries entry
                JOIN money_accounts account ON account.account_id = entry.account_id
                WHERE entry.operation_id = ?
                """)) {
            statement.setLong(1, -saga.total().cents());
            statement.setBytes(2, MoneySql.uuidBytes(saga.playerId()));
            statement.setLong(3, saga.total().cents());
            statement.setBytes(4, MoneySql.uuidBytes(saga.saleId()));
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()
                        || result.getInt("total_count") != 2
                        || result.getInt("source_count") != 1
                        || result.getInt("player_count") != 1
                        || result.next()) {
                    throw new SQLException("Sell ledger entries do not match the immutable saga.");
                }
            }
        }
        return decidedAt;
    }

    private MoneyTransactionRequest sellMoneyRequest(SellSagaSnapshot saga) {
        MoneyAmount amount = saga.total();
        return new MoneyTransactionRequest(
                saga.saleId(),
                MoneyOperationType.CREDIT_FROM_SYSTEM,
                MoneyTransactionReason.SELL,
                List.of(
                        new LedgerPosting(
                                MoneySystemAccount.SELL_SOURCE,
                                LedgerDirection.DEBIT,
                                amount),
                        new LedgerPosting(
                                new PlayerMoneyAccount(saga.playerId()),
                                LedgerDirection.CREDIT,
                                amount)),
                MoneyMetadata.of(Map.of(
                        "item_manifest_sha256", SellPayloadCodec.hex(saga.itemManifestSha256()),
                        "price_catalog_sha256", saga.priceCatalogFingerprint(),
                        "receipt_id", saga.receiptId().toString(),
                        "sale_id", saga.saleId().toString(),
                        "source", "shotzok_sell_v1")));
    }

    private SellSagaSnapshot advanceSellState(
            SellSagaSnapshot saga,
            SellSagaState target,
            String failureCode,
            byte[] proof,
            long happenedAt
    ) throws SQLException {
        String safeFailure = failureCode == null ? "" : failureCode;
        if (safeFailure.length() > 96) {
            throw new SQLException("Sell failure code exceeds the schema bound.");
        }
        int revision = saga.revision() + 1;
        try (PreparedStatement statement = connection.prepareStatement(
                """
                UPDATE sell_sagas
                SET state = ?, revision = ?,
                    escrowed_at_ms = CASE
                        WHEN ? = 'ESCROWED' THEN ?
                        ELSE escrowed_at_ms
                    END,
                    terminal_at_ms = CASE
                        WHEN ? IN ('COMPLETED', 'CANCELLED', 'RETURNED', 'MANUAL_HOLD') THEN ?
                        ELSE terminal_at_ms
                    END,
                    failure_code = ?
                WHERE sale_id = ? AND state = ? AND revision = ?
                """)) {
            statement.setString(1, target.name());
            statement.setInt(2, revision);
            statement.setString(3, target.name());
            statement.setLong(4, happenedAt);
            statement.setString(5, target.name());
            statement.setLong(6, happenedAt);
            if (safeFailure.isBlank()) {
                statement.setNull(7, java.sql.Types.VARCHAR);
            } else {
                statement.setString(7, safeFailure);
            }
            statement.setBytes(8, MoneySql.uuidBytes(saga.saleId()));
            statement.setString(9, saga.state().name());
            statement.setInt(10, saga.revision());
            requireSingleUpdate(statement, "advance sell saga");
        }
        insertSellTransition(
                saga.saleId(),
                revision,
                saga.state(),
                target,
                safeFailure.isBlank() ? target.name() : safeFailure,
                proof,
                happenedAt);
        return Objects.requireNonNull(findSellById(saga.saleId()));
    }

    private void insertSellReceipt(
            SellSagaSnapshot saga,
            byte[] canonical,
            byte[] hash,
            long completedAt
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                INSERT INTO sell_receipts(
                    receipt_id, sale_id, money_operation_id, player_uuid, total_cents,
                    item_manifest_sha256, price_catalog_sha256, receipt_canonical,
                    receipt_sha256, completed_at_ms
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            statement.setBytes(1, MoneySql.uuidBytes(saga.receiptId()));
            statement.setBytes(2, MoneySql.uuidBytes(saga.saleId()));
            statement.setBytes(3, MoneySql.uuidBytes(saga.saleId()));
            statement.setBytes(4, MoneySql.uuidBytes(saga.playerId()));
            statement.setLong(5, saga.total().cents());
            statement.setBytes(6, saga.itemManifestSha256());
            statement.setString(7, saga.priceCatalogFingerprint());
            statement.setBytes(8, canonical);
            statement.setBytes(9, hash);
            statement.setLong(10, completedAt);
            requireSingleUpdate(statement, "insert completed sell receipt");
        }
    }

    private void insertSellOutbox(
            SellSagaSnapshot saga,
            byte[] canonical,
            byte[] hash,
            long completedAt
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                INSERT INTO sell_outbox(
                    event_id, sale_id, receipt_id, player_uuid, payload_version,
                    payload_canonical, payload_sha256, created_at_ms
                ) VALUES (?, ?, ?, ?, 1, ?, ?, ?)
                """)) {
            statement.setBytes(1, MoneySql.uuidBytes(saga.eventId()));
            statement.setBytes(2, MoneySql.uuidBytes(saga.saleId()));
            statement.setBytes(3, MoneySql.uuidBytes(saga.receiptId()));
            statement.setBytes(4, MoneySql.uuidBytes(saga.playerId()));
            statement.setBytes(5, canonical);
            statement.setBytes(6, hash);
            statement.setLong(7, completedAt);
            requireSingleUpdate(statement, "insert completed sell outbox event");
        }
    }

    private List<CompletedSellReceipt.Line> aggregateReceiptLines(List<SellPreparedItem> items) {
        Map<String, long[]> aggregated = new java.util.TreeMap<>();
        for (SellPreparedItem item : items) {
            long[] values = aggregated.computeIfAbsent(
                    item.material().getKey().toString(),
                    ignored -> new long[] {0L, 0L});
            values[0] = Math.addExact(values[0], item.quantity());
            values[1] = Math.addExact(values[1], item.lineTotal().cents());
        }
        return aggregated.entrySet().stream()
                .map(entry -> new CompletedSellReceipt.Line(
                        entry.getKey(),
                        entry.getValue()[0],
                        MoneyAmount.ofCents(entry.getValue()[1])))
                .toList();
    }

    private StoredReceiptRow storedReceiptRow(ResultSet result) throws SQLException {
        return storedReceiptRow(
                result,
                MoneySql.uuid(result.getBytes("sale_id")));
    }

    private StoredReceiptRow storedReceiptRow(ResultSet result, UUID saleId)
            throws SQLException {
        return new StoredReceiptRow(
                result.getLong("receipt_sequence"),
                saleId,
                MoneySql.uuid(result.getBytes("receipt_id")),
                MoneySql.uuid(result.getBytes("money_operation_id")),
                MoneySql.uuid(result.getBytes("player_uuid")),
                result.getLong("total_cents"),
                result.getBytes("item_manifest_sha256"),
                result.getString("price_catalog_sha256"),
                result.getLong("completed_at_ms"),
                result.getBytes("receipt_canonical"),
                result.getBytes("receipt_sha256"));
    }

    private CompletedSellReceipt hydrateReceipt(StoredReceiptRow row)
            throws SQLException {
        SellSagaSnapshot saga = Objects.requireNonNull(findSellById(row.saleId()));
        byte[] expectedCanonical = SellPayloadCodec.receiptCanonical(
                saga,
                row.completedAtMillis());
        if (saga.state() != SellSagaState.COMPLETED
                || !row.receiptId().equals(saga.receiptId())
                || !row.moneyOperationId().equals(saga.saleId())
                || !row.playerId().equals(saga.playerId())
                || row.totalCents() != saga.total().cents()
                || !MessageDigest.isEqual(
                row.itemManifestSha256(),
                saga.itemManifestSha256())
                || !row.priceCatalogFingerprint().equals(
                saga.priceCatalogFingerprint())
                || !MessageDigest.isEqual(
                row.receiptCanonical(),
                expectedCanonical)
                || !MessageDigest.isEqual(
                row.receiptSha256(),
                SellPayloadCodec.sha256(expectedCanonical))) {
            throw new SQLException("Completed sell receipt does not match its immutable saga.");
        }
        return new CompletedSellReceipt(
                row.sequence(),
                row.saleId(),
                row.receiptId(),
                row.moneyOperationId(),
                row.playerId(),
                MoneyAmount.ofCents(row.totalCents()),
                aggregateReceiptLines(saga.items()),
                row.itemManifestSha256(),
                row.priceCatalogFingerprint(),
                Instant.ofEpochMilli(row.completedAtMillis()),
                row.receiptSha256());
    }

    private SellStorageResult sellResult(
            UUID saleId,
            SellStorageStatus status,
            SellSagaSnapshot saga,
            String failureCode
    ) {
        return new SellStorageResult(
                saleId,
                status,
                Optional.ofNullable(saga),
                failureCode);
    }

    // ---------------------------------------------------------------------------------
    // Bounty
    // ---------------------------------------------------------------------------------

    /**
     * Debits the contributor, credits the bounty escrow, appends the contribution and
     * advances the target aggregate in one durable commit.
     */
    BountyPlacementResult placeBounty(
            UUID contributionId,
            UUID targetId,
            UUID contributorId,
            MoneyAmount amount,
            MoneyAmount maximumAggregate,
            long routingPermit
    ) throws MoneyStoreException {
        ensureOpen();
        Objects.requireNonNull(contributionId, "contributionId");
        Objects.requireNonNull(targetId, "targetId");
        Objects.requireNonNull(contributorId, "contributorId");
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(maximumAggregate, "maximumAggregate");
        if (!amount.isPositive()) {
            throw new IllegalArgumentException("A bounty contribution must be positive.");
        }
        return sellTransaction(routingPermit, () -> {
            BountySqlStore bounties = requireBountyStore();
            if (bounties.contributionExists(contributionId)) {
                return BountyPlacementResult.of(
                        contributionId,
                        BountyStorageStatus.ALREADY_APPLIED,
                        bounties.findAggregate(targetId),
                        "");
            }

            BountyAggregateSnapshot existing = bounties.findAggregate(targetId);
            MoneyAmount projected;
            try {
                projected = existing == null ? amount : existing.total().plus(amount);
            } catch (ArithmeticException exception) {
                return BountyPlacementResult.failed(
                        contributionId,
                        BountyStorageStatus.LIMIT_EXCEEDED,
                        "BOUNTY_AGGREGATE_OVERFLOW");
            }
            if (projected.compareTo(maximumAggregate) > 0) {
                return BountyPlacementResult.failed(
                        contributionId,
                        BountyStorageStatus.LIMIT_EXCEEDED,
                        "BOUNTY_AGGREGATE_LIMIT");
            }

            UUID moneyOperationId = BountyOperationIds.placementMoneyId(contributionId);
            MoneyTransactionRequest money = new MoneyTransactionRequest(
                    moneyOperationId,
                    MoneyOperationType.BALANCED_POSTING,
                    MoneyTransactionReason.BOUNTY_PLACEMENT,
                    List.of(
                            new LedgerPosting(
                                    new PlayerMoneyAccount(contributorId),
                                    LedgerDirection.DEBIT,
                                    amount),
                            new LedgerPosting(
                                    MoneySystemAccount.BOUNTY_ESCROW,
                                    LedgerDirection.CREDIT,
                                    amount)),
                    MoneyMetadata.of(Map.of(
                            "bounty.contribution_id", contributionId.toString(),
                            "bounty.target", targetId.toString(),
                            "bounty.flow", "placement")));

            long now = Math.max(0L, clock.millis());
            BountyMoneyPosting posting = postMoneyInTransaction(money, now);
            if (!posting.result().applied()) {
                return BountyPlacementResult.failed(
                        contributionId,
                        mapBountyRejection(posting.result().status()),
                        posting.result().failureCode());
            }
            if (posting.replayed()) {
                throw new SQLException(
                        "Bounty placement Money posting exists without its contribution record.");
            }

            BountyAggregateSnapshot advanced = bounties.addToAggregate(targetId, existing, amount, now);
            bounties.insertContribution(
                    contributionId,
                    moneyOperationId,
                    targetId,
                    contributorId,
                    amount,
                    advanced.version(),
                    now);
            return BountyPlacementResult.of(
                    contributionId,
                    BountyStorageStatus.APPLIED,
                    advanced,
                    "");
        });
    }

    /**
     * Claims the target's complete bounty, clears that exact aggregate version, debits the
     * escrow and credits the recipient in one durable commit.
     */
    BountyPayoutResult payoutBounty(
            UUID targetId,
            UUID recipientId,
            String cause,
            long routingPermit
    ) throws MoneyStoreException {
        ensureOpen();
        Objects.requireNonNull(targetId, "targetId");
        Objects.requireNonNull(recipientId, "recipientId");
        Objects.requireNonNull(cause, "cause");
        String safeCause = cause.isBlank() ? "UNKNOWN" : cause.strip();
        if (safeCause.length() > 48) {
            safeCause = safeCause.substring(0, 48);
        }
        String settlementCause = safeCause;
        return sellTransaction(routingPermit, () -> {
            BountySqlStore bounties = requireBountyStore();
            BountyAggregateSnapshot claimed = bounties.findAggregate(targetId);
            if (claimed == null || !claimed.active()) {
                return BountyPayoutResult.unsettled(
                        targetId,
                        BountyStorageStatus.NO_BOUNTY,
                        recipientId,
                        "");
            }

            UUID payoutId = BountyOperationIds.payoutId(
                    targetId, claimed.version(), recipientId, settlementCause);
            if (bounties.payoutExists(payoutId)) {
                return BountyPayoutResult.unsettled(
                        targetId,
                        BountyStorageStatus.ALREADY_APPLIED,
                        recipientId,
                        "");
            }

            MoneyAmount total = claimed.total();
            UUID moneyOperationId = BountyOperationIds.payoutMoneyId(
                    targetId, claimed.version(), recipientId, settlementCause);
            MoneyTransactionRequest money = new MoneyTransactionRequest(
                    moneyOperationId,
                    MoneyOperationType.BALANCED_POSTING,
                    MoneyTransactionReason.BOUNTY_PAYOUT,
                    List.of(
                            new LedgerPosting(
                                    MoneySystemAccount.BOUNTY_ESCROW,
                                    LedgerDirection.DEBIT,
                                    total),
                            new LedgerPosting(
                                    new PlayerMoneyAccount(recipientId),
                                    LedgerDirection.CREDIT,
                                    total)),
                    MoneyMetadata.of(Map.of(
                            "bounty.payout_id", payoutId.toString(),
                            "bounty.target", targetId.toString(),
                            "bounty.claimed_version", String.valueOf(claimed.version()),
                            "bounty.cause", settlementCause,
                            "bounty.flow", "payout")));

            long now = Math.max(0L, clock.millis());
            BountyMoneyPosting posting = postMoneyInTransaction(money, now);
            if (!posting.result().applied()) {
                return BountyPayoutResult.unsettled(
                        targetId,
                        mapBountyRejection(posting.result().status()),
                        recipientId,
                        posting.result().failureCode());
            }
            if (posting.replayed()) {
                throw new SQLException(
                        "Bounty payout Money posting exists without its payout record.");
            }

            bounties.clearAggregate(claimed, now);
            MoneyAmount settled = bounties.settleContributions(targetId, payoutId);
            if (!settled.equals(total)) {
                throw new SQLException(
                        "Bounty payout would settle " + settled + " against an aggregate of " + total + ".");
            }
            bounties.insertPayout(
                    payoutId,
                    moneyOperationId,
                    targetId,
                    recipientId,
                    total,
                    claimed.version(),
                    settlementCause,
                    now);
            return BountyPayoutResult.settled(
                    targetId,
                    payoutId,
                    BountyStorageStatus.APPLIED,
                    recipientId,
                    total);
        });
    }

    List<BountyAggregateSnapshot> activeBounties(int limit) throws MoneyStoreException {
        ensureOpen();
        try {
            return requireBountyStore().activeAggregates(limit);
        } catch (SQLException exception) {
            throw storageFailure("Could not read active bounties.", exception);
        }
    }

    BountyReconciliationReport bountyReconciliation() throws MoneyStoreException {
        ensureOpen();
        try {
            return requireBountyStore().reconcile();
        } catch (SQLException exception) {
            throw storageFailure("Could not reconcile bounty escrow.", exception);
        }
    }

    private BountySqlStore requireBountyStore() throws SQLException {
        BountySqlStore store = bountyStore;
        if (store == null) {
            throw new SQLException("Bounty storage is unavailable.");
        }
        return store;
    }

    private static BountyStorageStatus mapBountyRejection(MoneyTransactionStatus status) {
        return switch (status) {
            case CONFLICTING_IDEMPOTENCY_KEY -> BountyStorageStatus.CONFLICTING_IDEMPOTENCY_KEY;
            case ROUTING_CONFLICT -> BountyStorageStatus.ROUTING_CONFLICT;
            case SERVICE_CLOSING -> BountyStorageStatus.SERVICE_CLOSING;
            case COMMIT_OUTCOME_UNKNOWN -> BountyStorageStatus.COMMIT_OUTCOME_UNKNOWN;
            case STORAGE_UNAVAILABLE -> BountyStorageStatus.STORAGE_UNAVAILABLE;
            default -> BountyStorageStatus.MONEY_REJECTED;
        };
    }

    /**
     * Applies one Money request inside the caller's open transaction, honouring ledger
     * idempotency. The caller must treat a replayed posting as authoritative and must never
     * reissue it under a fresh transaction ID.
     */
    private BountyMoneyPosting postMoneyInTransaction(
            MoneyTransactionRequest request,
            long now
    ) throws SQLException {
        CanonicalMoneyRequest canonical = payloadCodec.canonicalize(request);
        ExistingTransaction existing = findExisting(request.transactionId());
        if (existing != null) {
            MoneyTransactionResult replay = replayExisting(request, canonical, existing);
            insertAttempt(
                    request.transactionId(),
                    canonical.hash(),
                    replay.status().name(),
                    replay.status() != MoneyTransactionStatus.CONFLICTING_IDEMPOTENCY_KEY,
                    replay.failureCode());
            return new BountyMoneyPosting(replay, true);
        }

        settleBankTaxBeforeHeader(request, now);
        insertTransactionHeader(request, canonical, now);
        insertRequestPostings(request.transactionId(), canonical.postings());
        insertMetadata(request.transactionId(), request.metadata());

        MoneyTransactionValidator.ValidationResult validation = validator.validate(request);
        if (!validation.valid()) {
            MoneyTransactionResult rejected = reject(
                    request.transactionId(),
                    validation.status(),
                    validation.failureCode(),
                    now);
            insertAttempt(
                    request.transactionId(),
                    canonical.hash(),
                    rejected.status().name(),
                    false,
                    rejected.failureCode());
            return new BountyMoneyPosting(rejected, false);
        }

        LinkedHashMap<String, StoredAccount> accounts = loadAccounts(canonical.postings(), now);
        MoneyTransactionResult businessRejection = validateProjectedBalances(
                request.transactionId(),
                canonical.postings(),
                accounts,
                now);
        if (businessRejection != null) {
            insertAttempt(
                    request.transactionId(),
                    canonical.hash(),
                    businessRejection.status().name(),
                    false,
                    businessRejection.failureCode());
            return new BountyMoneyPosting(businessRejection, false);
        }

        insertLedgerEntries(request.transactionId(), canonical.postings(), accounts);
        finalizeTransaction(request.transactionId(), MoneyTransactionStatus.APPLIED, "", now);
        insertAttempt(
                request.transactionId(),
                canonical.hash(),
                MoneyTransactionStatus.APPLIED.name(),
                false,
                "");
        return new BountyMoneyPosting(
                new MoneyTransactionResult(
                        request.transactionId(),
                        MoneyTransactionStatus.APPLIED,
                        MoneyTransactionStatus.APPLIED,
                        Instant.ofEpochMilli(now),
                        ""),
                false);
    }

    private record BountyMoneyPosting(MoneyTransactionResult result, boolean replayed) {
    }

    com.shotzok.economy.bank.CashResult prepareCash(com.shotzok.economy.bank.CashPlan plan, long permit) throws MoneyStoreException {
        ensureOpen();
        return sellTransaction(permit, () -> cashStore.prepare(plan, clock.millis()));
    }

    com.shotzok.economy.bank.CashResult completeCash(UUID operation, UUID player, byte[] proof, long permit) throws MoneyStoreException {
        ensureOpen();
        return sellTransaction(permit, () -> cashStore.complete(operation, player, proof, clock.millis()));
    }

    Optional<com.shotzok.economy.bank.CashPlan> pendingCash(UUID player, long permit) throws MoneyStoreException {
        ensureOpen();
        return sellTransaction(permit, () -> cashStore.pending(player));
    }

    long flagCash(com.shotzok.economy.bank.CashToken token, String action, String evidence, long permit) throws MoneyStoreException {
        ensureOpen();
        return sellTransaction(permit, () -> cashStore.flag(token, action, evidence, clock.millis()));
    }

    List<com.shotzok.economy.bank.DupeCase> cashCases(long beforeId, int limit, long permit) throws MoneyStoreException {
        ensureOpen();
        return sellTransaction(permit, () -> cashStore.cases(beforeId, limit));
    }
    List<com.shotzok.economy.bank.DupeCase> cashCases(long beforeId, int limit, String filter, long permit) throws MoneyStoreException {
        ensureOpen(); return sellTransaction(permit, () -> cashStore.cases(beforeId, limit, false, filter));
    }
    long flagCashStack(List<com.shotzok.economy.bank.CashToken> tokens, String action, String evidence, long permit) throws MoneyStoreException {
        ensureOpen(); return sellTransaction(permit, () -> cashStore.flagStack(tokens, action, evidence, clock.millis()));
    }

    boolean reviewCash(long id, String actor, String action, String detail, long permit) throws MoneyStoreException {
        ensureOpen();
        return sellTransaction(permit, () -> cashStore.review(id, actor, action, detail, clock.millis()));
    }
    boolean reviewCash(long id, long version, String actor, String action, String detail, long permit) throws MoneyStoreException {
        ensureOpen();
        return sellTransaction(permit, () -> cashStore.review(id, version, actor, action, detail, clock.millis()));
    }

    List<com.shotzok.economy.bank.DupeCase> cashNotifications(long permit) throws MoneyStoreException {
        ensureOpen(); return sellTransaction(permit, () -> cashStore.cases(0, 1, true));
    }

    boolean acknowledgeCashNotification(long id, long version, long permit) throws MoneyStoreException {
        ensureOpen(); return sellTransaction(permit, () -> { cashStore.acknowledgeNotification(id, version); return true; });
    }

    com.shotzok.economy.bank.CashResult resolveCash(long id, long version, UUID operation, UUID recipient,
            String actor, String action, String reason, long permit) throws MoneyStoreException {
        ensureOpen(); return sellTransaction(permit, () -> cashStore.resolve(id, version, operation, recipient, actor, action, reason, clock.millis()));
    }

    com.shotzok.economy.bank.BankSnapshot bankSnapshot(UUID player, long permit) throws MoneyStoreException {
        ensureOpen();
        return sellTransaction(permit, () -> bankTaxStore.touch(player, clock.millis()));
    }

    java.util.Optional<com.shotzok.economy.bank.CashOperation> cashOperation(UUID operation, long permit) throws MoneyStoreException {
        ensureOpen(); return sellTransaction(permit, () -> cashStore.operation(operation));
    }
    boolean checkoutRecorded(UUID operation, long permit) throws MoneyStoreException {
        ensureOpen(); return sellTransaction(permit, () -> findExisting(operation) != null || requireAuctionStore().findPurchaseAttempt(operation) != null);
    }
    java.util.List<com.shotzok.economy.bank.CashCaseEvent> cashCaseHistory(long id, long before, long permit) throws MoneyStoreException {
        ensureOpen(); return sellTransaction(permit, () -> cashStore.history(id, before));
    }

    /** Collection period for bank tax, in whole UTC days. Safe to call from any thread. */
    void bankTaxPeriodDays(int days) {
        com.shotzok.economy.bank.BankTaxAccrual.periodMillis(days);
        bankTaxPeriodDays = days;
    }

    boolean configureBankTax(int basisPoints, long permit) throws MoneyStoreException {
        ensureOpen();
        return sellTransaction(permit, () -> bankTaxStore.configure(basisPoints, clock.millis()));
    }

    /**
     * Configures the rate and the collection period together. The period is applied on this
     * worker only after the rate committed, so a rejected or failed rate never leaves a new
     * period running next to the old rate.
     */
    boolean configureBankTax(int basisPoints, int periodDays, long permit) throws MoneyStoreException {
        com.shotzok.economy.bank.BankTaxAccrual.periodMillis(periodDays);
        boolean accepted = configureBankTax(basisPoints, permit);
        if (accepted) bankTaxPeriodDays = periodDays;
        return accepted;
    }

    long sweepBankTax(long afterAccount, int limit, long permit) throws MoneyStoreException {
        if (limit < 1 || limit > 100 || afterAccount < 0) throw new IllegalArgumentException("Invalid tax page");
        ensureOpen();
        return sellTransaction(permit, () -> {
            long last = afterAccount;
            for (UUID player : bankTaxStore.accountsAfter(afterAccount, limit)) {
                bankTaxStore.touch(player, clock.millis());
                last = findAccount(new PlayerMoneyAccount(player)).accountId();
            }
            return last == afterAccount ? 0L : last;
        });
    }

    private <T> T sellTransaction(long routingPermit, SellSqlOperation<T> operation)
            throws MoneyStoreException {
        if (!routingGate.permitStillValid(routingPermit)) {
            throw new MoneyStoreException(
                    "Money routing authority is unavailable.",
                    null,
                    false,
                    "ROUTING_CONFLICT");
        }
        boolean originalAutoCommit;
        try {
            originalAutoCommit = connection.getAutoCommit();
            if (!originalAutoCommit) {
                throw new SQLException("Money connection was left outside auto-commit mode.");
            }
            connection.setAutoCommit(false);
        } catch (SQLException exception) {
            throw storageFailure("Could not begin sell storage transaction.", exception);
        }
        boolean committed = false;
        boolean commitAttempted = false;
        try {
            T result = operation.run();
            faultInjector.at(MoneyStoreFaultInjector.FaultPoint.BEFORE_COMMIT);
            commitAttempted = true;
            commitWithRoutingPermit(routingPermit);
            faultInjector.at(
                    MoneyStoreFaultInjector.FaultPoint.AFTER_DURABLE_COMMIT_BEFORE_ACKNOWLEDGEMENT);
            committed = true;
            faultInjector.at(MoneyStoreFaultInjector.FaultPoint.AFTER_COMMIT);
            return result;
        } catch (SQLException | RuntimeException exception) {
            boolean rolledBack = rollbackAfterFailure(committed);
            if (exception instanceof CommitCancelledByShutdownException
                    && !committed
                    && rolledBack) {
                throw new MoneyStoreException(
                        "Sell storage commit was cancelled by shutdown.",
                        exception,
                        false,
                        "SERVICE_CLOSING");
            }
            if (exception instanceof RoutingInvalidatedException
                    && !committed
                    && rolledBack) {
                throw new MoneyStoreException(
                        "Sell storage commit was cancelled by the Money routing guard.",
                        exception,
                        false,
                        "ROUTING_CONFLICT");
            }
            boolean fatal = commitAttempted || !rolledBack || fatalSqlFailure(exception);
            throw new MoneyStoreException(
                    commitAttempted
                            ? "Sell storage commit outcome is unknown."
                            : "Sell storage transaction rolled back: " + safeMessage(exception),
                    exception,
                    fatal,
                    commitAttempted ? "COMMIT_OUTCOME_UNKNOWN" : "SELL_STORAGE_FAILURE");
        } finally {
            try {
                connection.setAutoCommit(originalAutoCommit);
            } catch (SQLException exception) {
                closeAfterFailure(exception);
                throw new MoneyStoreException(
                        "Could not restore Money connection after sell storage work.",
                        exception,
                        true);
            }
        }
    }

    @FunctionalInterface
    private interface SellSqlOperation<T> {
        T run() throws SQLException;
    }

    private void persistIntegrityHistory(
            MoneyIntegrityReport report,
            String checkType
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                """
                INSERT INTO money_integrity_history(
                    checked_at_ms, check_type, status, account_count, transaction_count,
                    ledger_entry_count, mismatch_count, summary
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            statement.setLong(1, report.checkedAt().toEpochMilli());
            statement.setString(2, checkType);
            statement.setString(3, report.healthy() ? "HEALTHY" : "CORRUPT");
            statement.setLong(4, report.accountCount());
            statement.setLong(5, report.transactionCount());
            statement.setLong(6, report.ledgerEntryCount());
            statement.setLong(7, report.balanceMismatchCount());
            statement.setString(8, report.healthy() ? "ok" : String.join("; ", report.violations()));
            requireSingleUpdate(statement, "record Money integrity report");
        }
    }

    private void requireSingleUpdate(PreparedStatement statement, String action) throws SQLException {
        if (statement.executeUpdate() != 1) {
            throw new SQLException("Could not " + action + ".");
        }
    }

    private void commitWithRoutingPermit(long routingPermit) throws SQLException {
        boolean shutdownAllowed = commitGate.runIfOpen(() -> {
            if (!routingGate.runIfPermitValid(routingPermit, () -> {
                faultInjector.at(
                        MoneyStoreFaultInjector.FaultPoint.INSIDE_COMMIT_GATE_BEFORE_SQLITE_COMMIT);
                if (!commitGate.isOpen()) {
                    throw new CommitCancelledByShutdownException();
                }
                connection.commit();
                if (!commitGate.isOpen()) {
                    throw new SQLException(
                            "Money commit crossed forced shutdown; its durable outcome must be "
                                    + "resolved by retrying the same transaction ID after restart.");
                }
            })) {
                throw new RoutingInvalidatedException();
            }
        });
        if (!shutdownAllowed) {
            throw new CommitCancelledByShutdownException();
        }
    }

    private void persistIntegrityHistoryIfOpen(
            MoneyIntegrityReport report,
            String trigger
    ) throws SQLException {
        if (!commitGate.runIfOpen(() -> {
            if (!commitGate.isOpen()) {
                throw new CommitCancelledByShutdownException();
            }
            persistIntegrityHistory(report, trigger);
        })) {
            throw new CommitCancelledByShutdownException();
        }
    }

    private boolean rollbackAfterFailure(boolean committed) {
        if (committed || connection == null) {
            return true;
        }
        try {
            connection.rollback();
            return true;
        } catch (SQLException rollbackFailure) {
            logger.log(Level.SEVERE, "Money transaction rollback failed.", rollbackFailure);
            return false;
        }
    }

    private boolean restoreAutoCommitAfterFailedBegin(SQLException originalFailure) {
        try {
            connection.setAutoCommit(true);
        } catch (SQLException restoreFailure) {
            originalFailure.addSuppressed(restoreFailure);
        }
        try {
            return connection.getAutoCommit();
        } catch (SQLException inspectionFailure) {
            originalFailure.addSuppressed(inspectionFailure);
            return false;
        }
    }

    private boolean fatalSqlFailure(Throwable failure) {
        if (failure instanceof AuctionIsolationException) {
            return false;
        }
        if (failure instanceof SQLiteException sqlite) {
            int code = sqlite.getResultCode().code;
            return code != 5 && code != 6;
        }
        return !(failure instanceof RoutingInvalidatedException);
    }

    private MoneyStoreException storageFailure(String action, Exception exception) {
        return new MoneyStoreException(
                action + " " + safeMessage(exception),
                exception,
                fatalSqlFailure(exception));
    }

    private MoneyTransactionResult unavailable(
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

    private MoneyTransactionResult resultAfterCommit(
            MoneyTransactionResult committedResult,
            long routingPermit
    ) {
        if (routingGate.permitStillValid(routingPermit)) {
            return committedResult;
        }
        return new MoneyTransactionResult(
                committedResult.transactionId(),
                MoneyTransactionStatus.ROUTING_CONFLICT,
                committedResult.originalStatus(),
                committedResult.completedAt(),
                "ROUTING_CONFLICT_AFTER_COMMIT");
    }

    private void ensureOpen() throws MoneyStoreException {
        try {
            if (connection == null || connection.isClosed()) {
                throw new MoneyStoreException("Money database is not open.", null, true);
            }
        } catch (SQLException exception) {
            throw new MoneyStoreException("Could not inspect Money database connection.", exception, true);
        }
    }

    private void closeAfterFailure(Throwable original) {
        try {
            close();
        } catch (SQLException | IOException | RuntimeException | LinkageError closeFailure) {
            original.addSuppressed(closeFailure);
        }
    }

    private void releaseProcessLock() throws IOException {
        IOException failure = null;
        if (processLock != null) {
            try {
                processLock.release();
            } catch (IOException exception) {
                failure = exception;
            } finally {
                processLock = null;
            }
        }
        if (lockChannel != null) {
            try {
                lockChannel.close();
            } catch (IOException exception) {
                if (failure == null) {
                    failure = exception;
                } else {
                    failure.addSuppressed(exception);
                }
            } finally {
                lockChannel = null;
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    private String safeMessage(Throwable exception) {
        String message = exception.getMessage();
        if (message == null || message.isBlank()) {
            return exception.getClass().getSimpleName();
        }
        String sanitized = message.replaceAll("[\\r\\n\\t]", " ");
        return sanitized.length() > 256 ? sanitized.substring(0, 256) : sanitized;
    }

    private record ExistingTransaction(
            byte[] payloadHash,
            byte[] payload,
            String state,
            String resultCode,
            String failureCode,
            long decidedAtMillis
    ) {
    }

    private record StoredAccount(
            long accountId,
            String accountKey,
            String kind,
            byte[] playerUuid,
            String systemCode,
            String systemPolicy,
            String state,
            long balanceCents,
            long revision
    ) {
    }

    private record StoredSellRow(
            UUID receiptId,
            UUID eventId,
            UUID playerId,
            SellSagaState state,
            int revision,
            String priceCatalogFingerprint,
            byte[] requestSha256,
            byte[] itemManifestSha256,
            long totalCents,
            long createdAtMillis,
            String failureCode
    ) {
    }

    private record StoredReceiptRow(
            long sequence,
            UUID saleId,
            UUID receiptId,
            UUID moneyOperationId,
            UUID playerId,
            long totalCents,
            byte[] itemManifestSha256,
            String priceCatalogFingerprint,
            long completedAtMillis,
            byte[] receiptCanonical,
            byte[] receiptSha256
    ) {
    }

    private record StoredOutboxRow(
            long sequence,
            UUID eventId,
            UUID saleId,
            UUID receiptId,
            UUID playerId,
            int payloadVersion,
            byte[] payloadCanonical,
            byte[] payloadSha256,
            long createdAtMillis,
            StoredReceiptRow receipt
    ) {
    }

    private static final class RoutingInvalidatedException extends SQLException {
        private RoutingInvalidatedException() {
            super("Money routing authority changed before commit.");
        }
    }

    private static final class CommitCancelledByShutdownException extends SQLException {
        private CommitCancelledByShutdownException() {
            super("Money commit was cancelled because the service is closing.");
        }
    }
}
