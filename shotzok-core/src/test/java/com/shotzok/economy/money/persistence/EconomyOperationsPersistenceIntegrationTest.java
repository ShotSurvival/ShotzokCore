package com.shotzok.economy.money.persistence;

import static com.shotzok.economy.money.persistence.MoneyTestFixture.await;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.economy.auction.AuctionListingState;
import com.shotzok.economy.auction.AuctionPreparedListing;
import com.shotzok.economy.auction.AuctionStorageStatus;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.MoneyMetadata;
import com.shotzok.economy.money.MoneyServiceState;
import com.shotzok.economy.money.MoneySystemAccount;
import com.shotzok.economy.money.MoneyTransactionReason;
import com.shotzok.economy.money.MoneyTransactionStatus;
import com.shotzok.economy.money.routing.MoneyRoutingReport;
import com.shotzok.economy.money.routing.MoneyRoutingStatus;
import com.shotzok.economy.operations.AuctionOperatorModels;
import com.shotzok.economy.operations.MoneyAccountSnapshot;
import com.shotzok.economy.operations.MoneyAdminAdjustment;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class EconomyOperationsPersistenceIntegrationTest {
    @TempDir
    private java.nio.file.Path temporaryDirectory;

    @Test
    void adminAdjustmentsRemainDoubleEntryAuditableAndReconciled() throws Exception {
        UUID player = id(1);
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory)) {
            assertEquals(MoneyServiceState.READY, fixture.start().state());
            MoneyAccountSnapshot start = await(fixture.service().account(player));
            assertEquals(MoneyAmount.ZERO, start.balance());

            var add = adjustment(
                    id(2), player, MoneyAdminAdjustment.Operation.ADD,
                    MoneyAmount.parse("25.50"), MoneyAmount.parse("25.50"),
                    Optional.empty(), "initial compensation");
            assertEquals(MoneyTransactionStatus.APPLIED,
                    await(fixture.service().adjust(add)).status());
            assertEquals(MoneyAmount.parse("25.50"),
                    await(fixture.service().account(player)).balance());

            var history = await(fixture.service().moneyHistory(player, 1, 10));
            assertEquals(1, history.entries().size());
            assertTrue(history.entries().getFirst().credit());
            assertEquals(MoneyTransactionReason.ADMIN_ADJUSTMENT,
                    history.entries().getFirst().reason());
            assertEquals("ADD by Operator", history.entries().getFirst().actorSummary());
            assertEquals(2L, fixture.queryLong(
                    "SELECT COUNT(*) FROM money_ledger_entries WHERE operation_id=x'"
                            + hex(id(2)) + "'"));
            assertEquals("initial compensation", fixture.queryString(
                    "SELECT metadata_value FROM money_transaction_metadata "
                            + "WHERE operation_id=x'" + hex(id(2))
                            + "' AND metadata_key='admin.reason'"));
            assertTrue(await(fixture.service().reconciliationReport()).healthy());
        }
    }

    @Test
    void addAndRemoveReportTheStoredBalanceNotThePreviewResult() throws Exception {
        UUID player = id(40);
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory)) {
            fixture.start();
            // The preview saw 0.00 and would print 5.00; a sale lands before confirmation.
            MoneyAccountSnapshot preview = await(fixture.service().account(player));
            assertEquals(MoneyAmount.ZERO, preview.balance());
            await(fixture.service().credit(
                    id(41), player, MoneySystemAccount.SELL_SOURCE,
                    MoneyAmount.parse("10.00"), MoneyTransactionReason.SELL,
                    MoneyMetadata.empty()));
            var add = adjustment(
                    id(42), player, MoneyAdminAdjustment.Operation.ADD,
                    MoneyAmount.parse("5.00"), MoneyAmount.parse("5.00"),
                    Optional.empty(), "compensation after preview");
            var added = await(fixture.service().adjustAndReadBalance(add));
            assertEquals(MoneyTransactionStatus.APPLIED, added.result().status());
            assertEquals(Optional.of(MoneyAmount.parse("15.00")), added.balanceAfter());

            var remove = adjustment(
                    id(43), player, MoneyAdminAdjustment.Operation.REMOVE,
                    MoneyAmount.parse("2.50"), MoneyAmount.parse("2.50"),
                    Optional.empty(), "correction");
            var removed = await(fixture.service().adjustAndReadBalance(remove));
            assertEquals(Optional.of(MoneyAmount.parse("12.50")), removed.balanceAfter());

            var tooMuch = adjustment(
                    id(44), player, MoneyAdminAdjustment.Operation.REMOVE,
                    MoneyAmount.parse("100.00"), MoneyAmount.parse("100.00"),
                    Optional.empty(), "rejected removal");
            var rejected = await(fixture.service().adjustAndReadBalance(tooMuch));
            assertFalse(rejected.result().applied());
            assertTrue(rejected.balanceAfter().isEmpty(), "no balance for a rejected adjustment");
            assertTrue(await(fixture.service().reconciliationReport()).healthy());
        }
    }

    @Test
    void setUsesBalanceAndRevisionCompareAndNeverLosesConcurrentUpdate() throws Exception {
        UUID player = id(10);
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory)) {
            fixture.start();
            await(fixture.service().credit(
                    id(11), player, MoneySystemAccount.SELL_SOURCE,
                    MoneyAmount.parse("10.00"), MoneyTransactionReason.SELL,
                    MoneyMetadata.empty()));
            MoneyAccountSnapshot preview = await(fixture.service().account(player));

            await(fixture.service().credit(
                    id(12), player, MoneySystemAccount.SELL_SOURCE,
                    MoneyAmount.parse("1.00"), MoneyTransactionReason.SELL,
                    MoneyMetadata.empty()));
            var stale = adjustment(
                    id(13), player, MoneyAdminAdjustment.Operation.SET,
                    MoneyAmount.parse("20.00"), MoneyAmount.parse("10.00"),
                    Optional.of(preview), "race test");
            assertEquals(MoneyTransactionStatus.STALE_BALANCE,
                    await(fixture.service().adjust(stale)).status());
            assertEquals(MoneyTransactionStatus.STALE_BALANCE,
                    await(fixture.service().adjust(stale)).status());
            assertEquals(MoneyAmount.parse("11.00"),
                    await(fixture.service().account(player)).balance());
            assertEquals(0L, fixture.queryLong(
                    "SELECT COUNT(*) FROM money_ledger_entries WHERE operation_id=x'"
                            + hex(id(13)) + "'"));
            assertTrue(await(fixture.service().reconciliationReport()).healthy(),
                    "A durable stale compare-and-adjust rejection must remain reconcilable.");

            MoneyAccountSnapshot fresh = await(fixture.service().account(player));
            var applied = adjustment(
                    id(14), player, MoneyAdminAdjustment.Operation.SET,
                    MoneyAmount.parse("20.00"), MoneyAmount.parse("9.00"),
                    Optional.of(fresh), "approved correction");
            assertEquals(MoneyTransactionStatus.APPLIED,
                    await(fixture.service().adjust(applied)).status());
            assertEquals(MoneyAmount.parse("20.00"),
                    await(fixture.service().account(player)).balance());
        }
    }

    @Test
    void setToExistingBalanceCreatesNoFakeLedgerTransaction() throws Exception {
        UUID player = id(20);
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory)) {
            fixture.start();
            MoneyAccountSnapshot snapshot = await(fixture.service().account(player));
            long transactionsBefore = fixture.queryLong(
                    "SELECT COUNT(*) FROM money_transactions");
            var noChange = adjustment(
                    id(21), player, MoneyAdminAdjustment.Operation.SET,
                    MoneyAmount.ZERO, MoneyAmount.ZERO, Optional.of(snapshot),
                    "verified no change");
            var result = await(fixture.service().adjust(noChange));
            assertEquals(MoneyTransactionStatus.ALREADY_APPLIED, result.status());
            assertEquals("NO_CHANGE", result.failureCode());
            assertEquals(transactionsBefore, fixture.queryLong(
                    "SELECT COUNT(*) FROM money_transactions"));
        }
    }

    @Test
    void evenNoChangeAdjustmentFailsClosedAfterRoutingConflict() throws Exception {
        UUID player = id(25);
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory)) {
            fixture.start();
            MoneyAccountSnapshot snapshot = await(fixture.service().account(player));
            fixture.gate().update(new MoneyRoutingReport(
                    MoneyRoutingStatus.CONFLICT,
                    MoneyTestFixture.NOW,
                    List.of("external authority"),
                    List.of("restart after cutover repair")));
            fixture.service().routingChanged();
            var noChange = adjustment(
                    id(26), player, MoneyAdminAdjustment.Operation.SET,
                    MoneyAmount.ZERO, MoneyAmount.ZERO, Optional.of(snapshot),
                    "routing guard");
            assertEquals(MoneyTransactionStatus.ROUTING_CONFLICT,
                    await(fixture.service().adjust(noChange)).status());
            assertEquals(0L, fixture.queryLong(
                    "SELECT COUNT(*) FROM money_transactions"));
        }
    }

    @Test
    void adminAuctionCancelCreatesOneUnchangedSellerClaimWithoutMoneyMutation()
            throws Exception {
        UUID seller = id(30);
        UUID listingId = id(31);
        UUID operationId = id(32);
        byte[] item = "exact-paper-item-with-components".getBytes(StandardCharsets.UTF_8);
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory)) {
            fixture.start();
            AuctionPreparedListing listing = new AuctionPreparedListing(
                    listingId,
                    seller,
                    MoneyAmount.parse("12.34"),
                    "minecraft:shulker_box",
                    1,
                    1,
                    1,
                    item,
                    sha256(item),
                    MoneyTestFixture.NOW.minusSeconds(60),
                    MoneyTestFixture.NOW.plusSeconds(3_600));
            assertEquals(AuctionStorageStatus.APPLIED,
                    await(fixture.service().prepare(listing, 5)).status());
            assertEquals(AuctionStorageStatus.APPLIED,
                    await(fixture.service().activate(listingId, sha256(item))).status());
            long moneyTransactions = fixture.queryLong(
                    "SELECT COUNT(*) FROM money_transactions");

            AuctionOperatorModels.AdminCancel request =
                    new AuctionOperatorModels.AdminCancel(
                            operationId, listingId, 1,
                            "PLAYER", id(99).toString(), "Operator",
                            "prohibited listing");
            var first = await(fixture.service().cancel(request));
            var replay = await(fixture.service().cancel(request));
            assertEquals(AuctionStorageStatus.APPLIED, first.status());
            assertEquals(AuctionStorageStatus.ALREADY_APPLIED, replay.status());
            assertEquals(AuctionListingState.CANCELLED,
                    first.listing().orElseThrow().state());
            assertEquals(1L, fixture.queryLong(
                    "SELECT COUNT(*) FROM auction_deliveries "
                            + "WHERE listing_id=x'" + hex(listingId)
                            + "' AND owner_uuid=x'" + hex(seller)
                            + "' AND kind='SELLER_RETURN' AND state='PENDING'"));
            assertEquals(1L, fixture.queryLong(
                    "SELECT COUNT(*) FROM auction_moderation_attempts "
                            + "WHERE operation_id=x'" + hex(operationId) + "'"));
            assertArrayEquals(item, first.delivery().orElseThrow().itemBytes());
            assertEquals(moneyTransactions, fixture.queryLong(
                    "SELECT COUNT(*) FROM money_transactions"));
            assertTrue(await(fixture.service().integrity()).healthy());
        }
    }

    @Test
    void soldOrStaleListingCannotBeModerationCancelled() throws Exception {
        UUID seller = id(40);
        UUID listingId = id(41);
        byte[] item = "item".getBytes(StandardCharsets.UTF_8);
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory)) {
            fixture.start();
            AuctionPreparedListing listing = new AuctionPreparedListing(
                    listingId, seller, MoneyAmount.parse("1.00"),
                    "minecraft:stone", 1, 1, 1, item, sha256(item),
                    MoneyTestFixture.NOW.minusSeconds(10),
                    MoneyTestFixture.NOW.plusSeconds(100));
            await(fixture.service().prepare(listing, 5));
            await(fixture.service().activate(listingId, sha256(item)));

            var stale = new AuctionOperatorModels.AdminCancel(
                    id(42), listingId, 0,
                    "CONSOLE", "console", "CONSOLE", "stale revision");
            assertEquals(AuctionStorageStatus.STALE_VERSION,
                    await(fixture.service().cancel(stale)).status());
            assertEquals(AuctionListingState.ACTIVE,
                    await(fixture.service().listing(listingId)).orElseThrow().state());
            assertFalse(await(fixture.service().holds(1, 10)).stream()
                    .anyMatch(row -> row.listingId().equals(listingId)));
        }
    }

    private static MoneyAdminAdjustment adjustment(
            UUID operationId,
            UUID playerId,
            MoneyAdminAdjustment.Operation operation,
            MoneyAmount requested,
            MoneyAmount delta,
            Optional<MoneyAccountSnapshot> expected,
            String reason
    ) {
        return new MoneyAdminAdjustment(
                operationId,
                playerId,
                operation,
                requested,
                delta,
                expected,
                MoneyMetadata.of(Map.of(
                        "admin.actor_type", "PLAYER",
                        "admin.actor_id", id(99).toString(),
                        "admin.actor_name", "Operator",
                        "admin.target_uuid", playerId.toString(),
                        "admin.operation", operation.name(),
                        "admin.reason", reason,
                        "admin.expected_balance_cents",
                        expected.map(value -> String.valueOf(value.balance().cents())).orElse(""),
                        "admin.expected_revision",
                        expected.map(value -> String.valueOf(value.revision())).orElse(""))));
    }

    private static byte[] sha256(byte[] value) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(value);
    }

    private static String hex(UUID uuid) {
        java.nio.ByteBuffer bytes = java.nio.ByteBuffer.allocate(16);
        bytes.putLong(uuid.getMostSignificantBits()).putLong(uuid.getLeastSignificantBits());
        return java.util.HexFormat.of().formatHex(bytes.array());
    }

    private static UUID id(int value) {
        return new UUID(0xB700000000000000L, value);
    }
}
