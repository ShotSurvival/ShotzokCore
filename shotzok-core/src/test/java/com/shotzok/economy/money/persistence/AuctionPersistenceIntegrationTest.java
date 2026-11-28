package com.shotzok.economy.money.persistence;

import static com.shotzok.economy.money.persistence.MoneyTestFixture.await;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.economy.auction.AuctionDeliveryState;
import com.shotzok.economy.auction.AuctionListingState;
import com.shotzok.economy.auction.AuctionListingSort;
import com.shotzok.economy.auction.AuctionPageRequest;
import com.shotzok.economy.auction.AuctionPreparedListing;
import com.shotzok.economy.auction.AuctionPurchaseRequest;
import com.shotzok.economy.auction.AuctionStorageStatus;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.MoneyMetadata;
import com.shotzok.economy.money.MoneyServiceState;
import com.shotzok.economy.money.MoneySystemAccount;
import com.shotzok.economy.money.MoneyTransactionReason;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(30)
class AuctionPersistenceIntegrationTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void boundedBatchLookupReturnsOnlyRequestedAuthoritativeRows() throws Exception {
        UUID seller = id(6000);
        UUID first = id(6001);
        UUID second = id(6002);
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory)) {
            fixture.start();
            await(fixture.service().prepare(
                    listing(first, seller, "1.00", new byte[] {1}, 1), 5));
            await(fixture.service().prepare(
                    listing(second, seller, "2.00", new byte[] {2}, 1), 5));
            await(fixture.service().activate(first, sha256(new byte[] {1})));
            await(fixture.service().activate(second, sha256(new byte[] {2})));

            var rows = await(fixture.service().listingsById(List.of(second)));

            assertEquals(1, rows.size());
            assertEquals(second, rows.getFirst().listingId());
            assertEquals(MoneyAmount.parse("2.00"), rows.getFirst().price());
        }
    }

    @Test
    void purchaseAtomicallyMovesMoneySellsListingAndCreatesOneDelivery() throws Exception {
        UUID seller = id(1);
        UUID buyer = id(2);
        UUID listingId = id(3);
        UUID purchaseId = id(4);
        byte[] item = "lossless-paper-item".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory)) {
            var startup = fixture.start();
            assertEquals(MoneyServiceState.READY, startup.state(), startup::diagnostic);
            assertEquals(MoneySchema.LATEST_VERSION,
                    fixture.queryLong("PRAGMA user_version"));
            fund(fixture, buyer, "50.00", 10);

            var prepared = await(fixture.service().prepare(
                    listing(listingId, seller, "12.34", item, 1),
                    5));
            assertEquals(
                    AuctionStorageStatus.APPLIED,
                    prepared.status(),
                    prepared::failureCode);
            assertEquals(AuctionListingState.PREPARING,
                    prepared.listing().orElseThrow().state());
            assertEquals(AuctionStorageStatus.APPLIED,
                    await(fixture.service().activate(
                            listingId,
                            sha256(item))).status());

            var applied = await(fixture.service().purchase(
                    new AuctionPurchaseRequest(purchaseId, listingId, 1, buyer)));
            var replay = await(fixture.service().purchase(
                    new AuctionPurchaseRequest(purchaseId, listingId, 1, buyer)));

            assertEquals(AuctionStorageStatus.APPLIED, applied.status());
            assertEquals(AuctionStorageStatus.ALREADY_APPLIED, replay.status());
            assertEquals(AuctionListingState.SOLD,
                    applied.listing().orElseThrow().state());
            assertEquals(AuctionDeliveryState.PENDING,
                    applied.delivery().orElseThrow().state());
            assertEquals(MoneyAmount.parse("37.66"),
                    await(fixture.service().balance(buyer)).balance().orElseThrow());
            assertEquals(MoneyAmount.parse("12.34"),
                    await(fixture.service().balance(seller)).balance().orElseThrow());
            assertEquals("AUCTION_SETTLEMENT", fixture.queryString(
                    "SELECT reason_code FROM money_transactions WHERE lower(hex(operation_id))='"
                            + purchaseId.toString().replace("-", "") + "'"));
            assertEquals(1L, fixture.queryLong(
                    "SELECT COUNT(*) FROM auction_deliveries"));
            assertEquals(1L, fixture.queryLong(
                    "SELECT COUNT(*) FROM auction_seller_notifications"));
            var notifications = await(fixture.service().notifications(seller, 10));
            assertEquals(1, notifications.size());
            var notification = notifications.getFirst();
            assertEquals(MoneyAmount.parse("12.34"), notification.received());
            assertEquals(
                    AuctionStorageStatus.APPLIED,
                    await(fixture.service().acknowledgeNotification(
                            notification.notificationId(), seller)).status());
            assertEquals(
                    AuctionStorageStatus.ALREADY_APPLIED,
                    await(fixture.service().acknowledgeNotification(
                            notification.notificationId(), seller)).status());
            assertTrue(await(fixture.service().notifications(seller, 10)).isEmpty());
            assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM sell_receipts"));
            assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM sell_outbox"));
            assertEquals(0L, fixture.queryLong(
                    """
                    SELECT projection.balance_cents
                    FROM money_balance_projection projection
                    JOIN money_accounts account USING(account_id)
                    WHERE account.system_code='auction_tax_sink'
                    """));
            assertTrue(await(fixture.service().reconciliationReport()).healthy());
        }
    }

    @Test
    void concurrentBuyersProduceOneWinnerAndPreserveEveryLoserBalance() throws Exception {
        UUID seller = id(20);
        UUID listingId = id(21);
        byte[] item = {1, 2, 3, 4};
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory)) {
            fixture.start();
            await(fixture.service().prepare(
                    listing(listingId, seller, "5.00", item, 1),
                    5));
            await(fixture.service().activate(listingId, sha256(item)));

            List<UUID> buyers = new ArrayList<>();
            for (int index = 0; index < 24; index++) {
                UUID buyer = id(100 + index);
                buyers.add(buyer);
                fund(fixture, buyer, "10.00", 1000 + index);
            }
            List<CompletableFuture<com.shotzok.economy.auction.AuctionStorageResult>> attempts =
                    new ArrayList<>();
            for (int index = 0; index < buyers.size(); index++) {
                attempts.add(fixture.service().purchase(
                        new AuctionPurchaseRequest(
                                id(2000 + index),
                                listingId,
                                1,
                                buyers.get(index))));
            }
            CompletableFuture.allOf(attempts.toArray(CompletableFuture[]::new)).get();
            long winners = attempts.stream()
                    .map(CompletableFuture::join)
                    .filter(result -> result.status() == AuctionStorageStatus.APPLIED)
                    .count();
            assertEquals(1L, winners);
            long total = 0L;
            for (UUID buyer : buyers) {
                total += await(fixture.service().balance(buyer))
                        .balance().orElseThrow().cents();
            }
            total += await(fixture.service().balance(seller))
                    .balance().orElseThrow().cents();
            assertEquals(24L * 1000L, total);
            assertEquals(1L, fixture.queryLong(
                    "SELECT COUNT(*) FROM money_transactions WHERE reason_code='AUCTION_SETTLEMENT'"));
            assertEquals(1L, fixture.queryLong("SELECT COUNT(*) FROM auction_deliveries"));
            assertTrue(await(fixture.service().reconciliationReport()).healthy());
        }
    }

    @Test
    void insufficientFundsAndSellerBalanceLimitLeaveListingActive() throws Exception {
        UUID seller = id(30);
        UUID buyer = id(31);
        byte[] item = {9, 8, 7};
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory)) {
            fixture.start();
            UUID first = id(32);
            await(fixture.service().prepare(listing(first, seller, "10.00", item, 1), 5));
            await(fixture.service().activate(first, sha256(item)));
            var insufficient = await(fixture.service().purchase(
                    new AuctionPurchaseRequest(id(33), first, 1, buyer)));
            assertEquals(AuctionStorageStatus.INSUFFICIENT_FUNDS, insufficient.status());
            assertEquals(AuctionListingState.ACTIVE,
                    await(fixture.service().listing(first)).orElseThrow().state());

            for (int index = 0; index < 9; index++) {
                fund(fixture, seller, "10000000.00", 340 + index);
            }
            fund(fixture, seller, "9999999.99", 349);
            fund(fixture, buyer, "20.00", 35);
            UUID second = id(36);
            await(fixture.service().prepare(listing(second, seller, "0.02", item, 1), 5));
            await(fixture.service().activate(second, sha256(item)));
            var capped = await(fixture.service().purchase(
                    new AuctionPurchaseRequest(id(37), second, 1, buyer)));
            assertEquals(AuctionStorageStatus.SELLER_BALANCE_LIMIT, capped.status());
            assertEquals(AuctionListingState.ACTIVE,
                    await(fixture.service().listing(second)).orElseThrow().state());
            assertEquals(MoneyAmount.parse("20.00"),
                    await(fixture.service().balance(buyer)).balance().orElseThrow());
        }
    }

    @Test
    void cancelExpireLeaseDeliveryAndRestartAreIdempotent() throws Exception {
        UUID seller = id(40);
        byte[] cancelledItem = {4, 0};
        byte[] expiredItem = {4, 1};
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory)) {
            fixture.start();
            UUID cancelled = id(41);
            await(fixture.service().prepare(
                    listing(cancelled, seller, "1.00", cancelledItem, 1), 5));
            await(fixture.service().activate(cancelled, sha256(cancelledItem)));
            var cancelledResult = await(fixture.service().cancel(
                    cancelled, 1, seller));
            assertEquals(AuctionListingState.CANCELLED,
                    cancelledResult.listing().orElseThrow().state());

            UUID expired = id(42);
            await(fixture.service().prepare(
                    listing(expired, seller, "2.00", expiredItem, -1), 5));
            await(fixture.service().activate(expired, sha256(expiredItem)));
            assertEquals(1, await(fixture.service().expire(
                    Instant.MAX, 10)).size());
            assertEquals(MoneyServiceState.READY, fixture.service().state());

            var claims = await(fixture.service().claims(seller, 10));
            assertEquals(2, claims.size());
            for (int index = 0; index < claims.size(); index++) {
                var claim = claims.get(index);
                assertEquals(claim.deliveryId(), await(fixture.service().delivery(claim.deliveryId(), seller))
                        .orElseThrow().deliveryId());
                assertTrue(await(fixture.service().delivery(claim.deliveryId(), UUID.randomUUID())).isEmpty());
                UUID lease = id(43 + index);
                assertEquals(AuctionStorageStatus.APPLIED,
                        await(fixture.service().leaseDelivery(
                                claim.deliveryId(), seller, lease)).status());
                assertEquals(AuctionStorageStatus.ALREADY_APPLIED,
                        await(fixture.service().leaseDelivery(
                                claim.deliveryId(), seller, lease)).status());
                byte[] proof = deliveryProof(
                        claim.deliveryId(),
                        claim.itemSha256(),
                        claim.kind()
                                == com.shotzok.economy.auction.AuctionDeliveryKind.BUYER_PURCHASE
                                ? "AUCTION_DELIVERED" : "AUCTION_RECLAIMED");
                assertEquals(AuctionStorageStatus.APPLIED,
                        await(fixture.service().completeDelivery(
                                claim.deliveryId(), seller, lease, proof)).status());
                assertEquals(AuctionStorageStatus.ALREADY_APPLIED,
                        await(fixture.service().completeDelivery(
                                claim.deliveryId(), seller, lease, proof)).status());
                assertEquals(AuctionDeliveryState.DELIVERED,
                        await(fixture.service().delivery(claim.deliveryId(), seller)).orElseThrow().state());
            }

            fixture.restart();
            var storedCancelled = await(fixture.service().listing(cancelled)).orElseThrow();
            var storedExpired = await(fixture.service().listing(expired)).orElseThrow();
            assertEquals(AuctionListingState.CANCELLED, storedCancelled.state());
            assertEquals(AuctionListingState.EXPIRED, storedExpired.state());
            assertArrayEquals(cancelledItem, storedCancelled.itemBytes());
            assertArrayEquals(expiredItem, storedExpired.itemBytes());
            assertEquals(0, await(fixture.service().claims(seller, 10)).size());
        }
    }

    @Test
    void conflictingListingAndPurchaseIdsNeverMutateAuthority() throws Exception {
        UUID seller = id(50);
        UUID buyer = id(51);
        UUID listingId = id(52);
        byte[] item = {5, 2};
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory)) {
            fixture.start();
            var original = listing(listingId, seller, "3.00", item, 1);
            assertEquals(AuctionStorageStatus.APPLIED,
                    await(fixture.service().prepare(original, 5)).status());
            assertEquals(AuctionStorageStatus.CONFLICTING_IDEMPOTENCY_KEY,
                    await(fixture.service().prepare(
                            listing(listingId, seller, "4.00", item, 1), 5)).status());
            await(fixture.service().activate(listingId, sha256(item)));
            fund(fixture, buyer, "10.00", 53);
            UUID operation = id(54);
            assertEquals(AuctionStorageStatus.APPLIED,
                    await(fixture.service().purchase(
                            new AuctionPurchaseRequest(
                                    operation, listingId, 1, buyer))).status());
            assertEquals(AuctionStorageStatus.CONFLICTING_IDEMPOTENCY_KEY,
                    await(fixture.service().purchase(
                            new AuctionPurchaseRequest(
                                    operation, listingId, 1, id(55)))).status());
            assertEquals(MoneyAmount.parse("7.00"),
                    await(fixture.service().balance(buyer)).balance().orElseThrow());
        }
    }

    @Test
    void buyCancelAndExpireRacesHaveExactlyOneAuthoritativeWinner() throws Exception {
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory)) {
            fixture.start();
            UUID seller = id(60);
            UUID buyer = id(61);
            fund(fixture, buyer, "20.00", 62);

            UUID cancelRace = id(63);
            byte[] firstItem = {6, 3};
            await(fixture.service().prepare(
                    listing(cancelRace, seller, "4.00", firstItem, 1), 5));
            await(fixture.service().activate(cancelRace, sha256(firstItem)));
            var buy = fixture.service().purchase(
                    new AuctionPurchaseRequest(id(64), cancelRace, 1, buyer));
            var cancel = fixture.service().cancel(cancelRace, 1, seller);
            CompletableFuture.allOf(buy, cancel).get();
            AuctionListingState cancelRaceState =
                    await(fixture.service().listing(cancelRace)).orElseThrow().state();
            assertTrue(cancelRaceState == AuctionListingState.SOLD
                    || cancelRaceState == AuctionListingState.CANCELLED);

            UUID expireRace = id(65);
            byte[] secondItem = {6, 5};
            await(fixture.service().prepare(
                    listing(expireRace, seller, "3.00", secondItem, -1), 5));
            await(fixture.service().activate(expireRace, sha256(secondItem)));
            var secondBuy = fixture.service().purchase(
                    new AuctionPurchaseRequest(id(66), expireRace, 1, buyer));
            var expire = fixture.service().expire(MoneyTestFixture.NOW, 10);
            CompletableFuture.allOf(secondBuy, expire).get();
            AuctionListingState expireRaceState =
                    await(fixture.service().listing(expireRace)).orElseThrow().state();
            assertTrue(expireRaceState == AuctionListingState.SOLD
                    || expireRaceState == AuctionListingState.EXPIRED);

            long sold = (cancelRaceState == AuctionListingState.SOLD ? 1 : 0)
                    + (expireRaceState == AuctionListingState.SOLD ? 1 : 0);
            assertEquals(sold, fixture.queryLong(
                    "SELECT COUNT(*) FROM money_transactions "
                            + "WHERE reason_code='AUCTION_SETTLEMENT'"));
            assertEquals(2L, fixture.queryLong("SELECT COUNT(*) FROM auction_deliveries"));
            var auctionIntegrity = await(fixture.service().auctionIntegrityReport());
            assertTrue(auctionIntegrity.healthy(), auctionIntegrity.violations()::toString);
        }
    }

    @Test
    void injectedAuctionBoundariesRollbackOrRecoverWithSameOperation() throws Exception {
        MoneyStoreFaultInjector.FaultPoint[] rollbackPoints = {
                MoneyStoreFaultInjector.FaultPoint.AFTER_AUCTION_MONEY_POSTING,
                MoneyStoreFaultInjector.FaultPoint.AFTER_AUCTION_DELIVERY_INTENT
        };
        for (int index = 0; index < rollbackPoints.length; index++) {
            ArmableFailOnce injector = new ArmableFailOnce(rollbackPoints[index]);
            Path root = temporaryDirectory.resolve("rollback-" + index);
            try (MoneyTestFixture fixture = MoneyTestFixture.ready(root, injector)) {
                fixture.start();
                UUID seller = id(70 + index * 10);
                UUID buyer = id(71 + index * 10);
                UUID listingId = id(72 + index * 10);
                byte[] item = {(byte) index, 7, 2};
                fund(fixture, buyer, "10.00", 73 + index * 10);
                await(fixture.service().prepare(
                        listing(listingId, seller, "2.00", item, 1), 5));
                await(fixture.service().activate(listingId, sha256(item)));
                injector.arm();
                var failed = await(fixture.service().purchase(
                        new AuctionPurchaseRequest(
                                id(74 + index * 10), listingId, 1, buyer)));
                assertEquals(AuctionStorageStatus.STORAGE_UNAVAILABLE, failed.status());
                fixture.restart();
                assertEquals(AuctionListingState.ACTIVE,
                        await(fixture.service().listing(listingId)).orElseThrow().state());
                assertEquals(MoneyAmount.parse("10.00"),
                        await(fixture.service().balance(buyer)).balance().orElseThrow());
                assertEquals(MoneyAmount.ZERO,
                        await(fixture.service().balance(seller)).balance().orElseThrow());
                assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM auction_deliveries"));
            }
        }

        ArmableFailOnce unknownInjector = new ArmableFailOnce(
                MoneyStoreFaultInjector.FaultPoint
                        .AFTER_DURABLE_COMMIT_BEFORE_ACKNOWLEDGEMENT);
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(
                temporaryDirectory.resolve("unknown"), unknownInjector)) {
            fixture.start();
            UUID seller = id(90);
            UUID buyer = id(91);
            UUID listingId = id(92);
            UUID operationId = id(93);
            byte[] item = {9, 2};
            fund(fixture, buyer, "10.00", 94);
            await(fixture.service().prepare(
                    listing(listingId, seller, "2.50", item, 1), 5));
            await(fixture.service().activate(listingId, sha256(item)));
            unknownInjector.arm();
            var unknown = await(fixture.service().purchase(
                    new AuctionPurchaseRequest(operationId, listingId, 1, buyer)));
            assertEquals(AuctionStorageStatus.COMMIT_OUTCOME_UNKNOWN, unknown.status());
            fixture.restart();
            var replay = await(fixture.service().purchase(
                    new AuctionPurchaseRequest(operationId, listingId, 1, buyer)));
            assertEquals(AuctionStorageStatus.ALREADY_APPLIED, replay.status());
            assertEquals(MoneyAmount.parse("7.50"),
                    await(fixture.service().balance(buyer)).balance().orElseThrow());
            assertEquals(MoneyAmount.parse("2.50"),
                    await(fixture.service().balance(seller)).balance().orElseThrow());
            assertEquals(1L, fixture.queryLong("SELECT COUNT(*) FROM auction_deliveries"));
        }
    }

    @Test
    void auctionCorruptionBlocksOnlyAuctionWhileMoneyRemainsReady() throws Exception {
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory)) {
            fixture.start();
            fixture.shutdown();
            fixture.executeSql(
                    """
                    INSERT INTO auction_listings(
                        listing_id, seller_uuid, price_cents, material_key, quantity,
                        serialization_version, server_data_version, item_bytes,
                        item_sha256, state, revision,
                        created_at_ms, expires_at_ms
                    ) VALUES (
                        X'0000000000000000000000000000AA01',
                        X'0000000000000000000000000000AA02',
                        100, 'minecraft:stone', 1, 1, 1, X'01',
                        X'4BF5122F344554C53BDE2EBB8CD2B7E3D1600AD631C385A5D7CCE23C7785459A',
                        'PREPARING', 0, 1, 2
                    )
                    """);
            fixture.restart();
            var report = await(fixture.service().auctionIntegrityReport());
            assertFalse(report.healthy());
            assertTrue(report.violations().stream()
                    .anyMatch(value -> value.startsWith("LISTING_TRANSITION_COUNT")));
            var blocked = await(fixture.service().prepare(
                    listing(id(101), id(102), "1.00", new byte[] {1}, 1), 5));
            assertEquals(AuctionStorageStatus.STORAGE_UNAVAILABLE, blocked.status());
            assertEquals(MoneyServiceState.READY, fixture.service().state());
            fund(fixture, id(103), "1.00", 104);
            assertEquals(MoneyAmount.parse("1.00"),
                    await(fixture.service().balance(id(103))).balance().orElseThrow());
        }
    }

    @Test
    void deliveryRequiresTheExactDurabilityProof() throws Exception {
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory)) {
            fixture.start();
            UUID seller = id(110);
            byte[] item = {1, 1, 0};
            UUID listingId = id(111);
            await(fixture.service().prepare(
                    listing(listingId, seller, "1.00", item, 1), 5));
            await(fixture.service().activate(listingId, sha256(item)));
            var cancelled = await(fixture.service().cancel(listingId, 1, seller));
            var claim = cancelled.delivery().orElseThrow();
            UUID lease = id(112);
            await(fixture.service().leaseDelivery(claim.deliveryId(), seller, lease));
            assertEquals(AuctionStorageStatus.ILLEGAL_STATE,
                    await(fixture.service().completeDelivery(
                            claim.deliveryId(), seller, lease, new byte[32])).status());
            byte[] proof = deliveryProof(
                    claim.deliveryId(), claim.itemSha256(), "AUCTION_RECLAIMED");
            assertEquals(AuctionStorageStatus.APPLIED,
                    await(fixture.service().completeDelivery(
                            claim.deliveryId(), seller, lease, proof)).status());
        }
    }

    /**
     * Audit regression: a stale LEASED snapshot (Claimable view, cancel replay)
     * re-presents its own lease token. Once the row is DELIVERED, SQLite must
     * refuse that token, so the item cannot be inserted a second time.
     */
    @Test
    void deliveredClaimCannotBeLeasedOrDeliveredAgain() throws Exception {
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory)) {
            fixture.start();
            UUID seller = id(130);
            byte[] item = {1, 3, 0};
            UUID listingId = id(131);
            await(fixture.service().prepare(
                    listing(listingId, seller, "1.00", item, 1), 5));
            await(fixture.service().activate(listingId, sha256(item)));
            var claim = await(fixture.service().cancel(listingId, 1, seller))
                    .delivery().orElseThrow();
            assertEquals(AuctionDeliveryState.PENDING, claim.state());
            UUID lease = id(132);
            var leased = await(fixture.service().leaseDelivery(claim.deliveryId(), seller, lease));
            assertEquals(AuctionStorageStatus.APPLIED, leased.status());
            var staleLeasedSnapshot = leased.delivery().orElseThrow();
            assertEquals(AuctionDeliveryState.LEASED, staleLeasedSnapshot.state());
            byte[] proof = deliveryProof(
                    claim.deliveryId(), claim.itemSha256(), "AUCTION_RECLAIMED");
            assertEquals(AuctionStorageStatus.APPLIED,
                    await(fixture.service().completeDelivery(
                            claim.deliveryId(), seller, lease, proof)).status());

            // The stale snapshot's own token no longer leases anything.
            assertEquals(AuctionStorageStatus.ILLEGAL_STATE,
                    await(fixture.service().leaseDelivery(
                            claim.deliveryId(), seller,
                            staleLeasedSnapshot.leaseToken().orElseThrow())).status());
            assertEquals(AuctionStorageStatus.ILLEGAL_STATE,
                    await(fixture.service().leaseDelivery(
                            claim.deliveryId(), seller, id(133))).status());
            // A cancel replay may report the delivery, but only as DELIVERED.
            var replay = await(fixture.service().cancel(listingId, 1, seller));
            assertEquals(AuctionStorageStatus.ALREADY_APPLIED, replay.status());
            assertEquals(AuctionDeliveryState.DELIVERED,
                    replay.delivery().orElseThrow().state());
            assertEquals(AuctionDeliveryState.DELIVERED,
                    await(fixture.service().delivery(claim.deliveryId(), seller))
                            .orElseThrow().state());
            assertTrue(await(fixture.service().claims(seller, 10)).isEmpty());
        }
    }

    @Test
    void activeListingPagesUseStablePriceAndSequenceKeysets() throws Exception {
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory)) {
            fixture.start();
            UUID seller = id(120);
            String[] prices = {"5.00", "1.00", "5.00", "3.00"};
            for (int index = 0; index < prices.length; index++) {
                UUID listingId = id(121 + index);
                byte[] item = {(byte) (12 + index)};
                await(fixture.service().prepare(
                        listing(listingId, seller, prices[index], item, 5), 10));
                await(fixture.service().activate(listingId, sha256(item)));
            }

            AuctionPageRequest firstRequest = AuctionPageRequest.first(
                    AuctionListingSort.LOWEST_PRICE, 2);
            var first = await(fixture.service().activeListings(firstRequest));
            assertEquals(List.of("1.00", "3.00"),
                    first.stream().map(value -> value.price().format()).toList());
            var second = await(fixture.service().activeListings(
                    new AuctionPageRequest(
                            AuctionListingSort.LOWEST_PRICE,
                            java.util.Optional.of(firstRequest.cursorFor(first.getLast())),
                            2)));
            assertEquals(List.of("5.00", "5.00"),
                    second.stream().map(value -> value.price().format()).toList());
            assertTrue(second.getFirst().sequence() < second.getLast().sequence());

            var highest = await(fixture.service().activeListings(
                    AuctionPageRequest.first(AuctionListingSort.HIGHEST_PRICE, 4)));
            assertEquals(List.of("5.00", "5.00", "3.00", "1.00"),
                    highest.stream().map(value -> value.price().format()).toList());
            assertTrue(highest.getFirst().sequence() > highest.get(1).sequence());
        }
    }

    private static AuctionPreparedListing listing(
            UUID listingId,
            UUID seller,
            String price,
            byte[] item,
            long expiryDayOffset
    ) {
        Instant created = MoneyTestFixture.NOW.minusSeconds(60);
        return new AuctionPreparedListing(
                listingId,
                seller,
                MoneyAmount.parse(price),
                "minecraft:diamond",
                1,
                1,
                1,
                item,
                sha256(item),
                created,
                created.plusSeconds(expiryDayOffset > 0 ? 86_400 : 30));
    }

    private static void fund(
            MoneyTestFixture fixture,
            UUID player,
            String amount,
            int operation
    ) throws Exception {
        await(fixture.service().credit(
                id(operation),
                player,
                MoneySystemAccount.SELL_SOURCE,
                MoneyAmount.parse(amount),
                MoneyTransactionReason.SELL,
                MoneyMetadata.empty()));
    }

    private static byte[] sha256(byte[] value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value);
        } catch (Exception exception) {
            throw new AssertionError(exception);
        }
    }

    private static byte[] deliveryProof(
            UUID deliveryId,
            byte[] itemHash,
            String phase
    ) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(deliveryId.toString().getBytes(StandardCharsets.US_ASCII));
            digest.update((byte) 0);
            digest.update(itemHash);
            digest.update((byte) 0);
            digest.update(phase.getBytes(StandardCharsets.US_ASCII));
            return digest.digest();
        } catch (Exception exception) {
            throw new AssertionError(exception);
        }
    }

    private static UUID id(int value) {
        return new UUID(0xA500000000000000L, value);
    }

    private static final class ArmableFailOnce implements MoneyStoreFaultInjector {
        private final FaultPoint target;
        private final AtomicBoolean armed = new AtomicBoolean();

        private ArmableFailOnce(FaultPoint target) {
            this.target = target;
        }

        private void arm() {
            armed.set(true);
        }

        @Override
        public void at(FaultPoint point) throws SQLException {
            if (point == target && armed.compareAndSet(true, false)) {
                throw new SQLException("Injected auction boundary failure at " + point);
            }
        }
    }
}
