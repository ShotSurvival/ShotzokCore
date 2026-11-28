package com.shotzok.economy.money.persistence;

import static com.shotzok.economy.money.persistence.MoneyTestFixture.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.economy.auction.AuctionListingState;
import com.shotzok.economy.auction.AuctionPreparedListing;
import com.shotzok.economy.auction.AuctionPurchaseRequest;
import com.shotzok.economy.auction.AuctionStorageStatus;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.MoneyMetadata;
import com.shotzok.economy.money.MoneySystemAccount;
import com.shotzok.economy.money.MoneyTransactionReason;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(60)
class AuctionLifecycleModelTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void thousandsOfRandomizedActionsMatchTrustedLifecycleModel() throws Exception {
        Random random = new Random(0x5A17C710L);
        int listingCount = 120;
        int actionCount = 2_500;
        UUID seller = id(1);
        List<UUID> buyers = List.of(id(2), id(3), id(4), id(5));
        List<ModelListing> model = new ArrayList<>(listingCount);

        try (MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory)) {
            fixture.start();
            for (int index = 0; index < buyers.size(); index++) {
                fund(fixture, buyers.get(index), "1000.00", 10 + index);
            }
            for (int index = 0; index < listingCount; index++) {
                UUID listingId = id(1_000 + index);
                byte[] item = {(byte) index, (byte) (index >>> 8), 0x5A};
                AuctionPreparedListing prepared = new AuctionPreparedListing(
                        listingId,
                        seller,
                        MoneyAmount.parse("1.00"),
                        "minecraft:stone",
                        1,
                        1,
                        1,
                        item,
                        sha256(item),
                        MoneyTestFixture.NOW.minusSeconds(60),
                        MoneyTestFixture.NOW.plusSeconds(3_600 + index));
                assertEquals(AuctionStorageStatus.APPLIED,
                        await(fixture.service().prepare(prepared, listingCount)).status());
                assertEquals(AuctionStorageStatus.APPLIED,
                        await(fixture.service().activate(listingId, sha256(item))).status());
                model.add(new ModelListing(listingId));
            }

            int nextOperation = 10_000;
            for (int action = 0; action < actionCount; action++) {
                ModelListing selected = model.get(random.nextInt(model.size()));
                if (selected.state == AuctionListingState.ACTIVE) {
                    if (random.nextBoolean()) {
                        var result = await(fixture.service().cancel(
                                selected.listingId, 1, seller));
                        assertEquals(AuctionStorageStatus.APPLIED, result.status());
                        selected.state = AuctionListingState.CANCELLED;
                    } else {
                        selected.buyer = buyers.get(random.nextInt(buyers.size()));
                        selected.operation = id(nextOperation++);
                        var result = await(fixture.service().purchase(
                                new AuctionPurchaseRequest(
                                        selected.operation,
                                        selected.listingId,
                                        1,
                                        selected.buyer)));
                        assertEquals(AuctionStorageStatus.APPLIED, result.status());
                        selected.state = AuctionListingState.SOLD;
                    }
                } else if (selected.state == AuctionListingState.SOLD) {
                    var replay = await(fixture.service().purchase(
                            new AuctionPurchaseRequest(
                                    selected.operation,
                                    selected.listingId,
                                    1,
                                    selected.buyer)));
                    assertEquals(AuctionStorageStatus.ALREADY_APPLIED, replay.status());
                } else {
                    var replay = await(fixture.service().cancel(
                            selected.listingId, 1, seller));
                    assertEquals(AuctionStorageStatus.ALREADY_APPLIED, replay.status());
                }
                assertEquals(
                        selected.state,
                        await(fixture.service().listing(selected.listingId))
                                .orElseThrow().state());
            }

            for (ModelListing unresolved : model) {
                if (unresolved.state == AuctionListingState.ACTIVE) {
                    await(fixture.service().cancel(unresolved.listingId, 1, seller));
                    unresolved.state = AuctionListingState.CANCELLED;
                }
            }
            long expectedSold = model.stream()
                    .filter(value -> value.state == AuctionListingState.SOLD)
                    .count();
            assertEquals(expectedSold, fixture.queryLong(
                    "SELECT COUNT(*) FROM auction_listings WHERE state='SOLD'"));
            assertEquals(listingCount - expectedSold, fixture.queryLong(
                    "SELECT COUNT(*) FROM auction_listings WHERE state='CANCELLED'"));
            assertEquals(listingCount, fixture.queryLong(
                    "SELECT COUNT(*) FROM auction_deliveries"));
            assertEquals(expectedSold, fixture.queryLong(
                    "SELECT COUNT(*) FROM money_transactions "
                            + "WHERE reason_code='AUCTION_SETTLEMENT'"));
            long total = await(fixture.service().balance(seller))
                    .balance().orElseThrow().cents();
            for (UUID buyer : buyers) {
                total += await(fixture.service().balance(buyer))
                        .balance().orElseThrow().cents();
            }
            assertEquals(400_000L, total);
            var auctionIntegrity = await(fixture.service().auctionIntegrityReport());
            assertTrue(auctionIntegrity.healthy(), auctionIntegrity.violations()::toString);
            assertTrue(await(fixture.service().reconciliationReport()).healthy());
        }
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

    private static UUID id(int value) {
        return new UUID(0xA600000000000000L, value);
    }

    private static final class ModelListing {
        private final UUID listingId;
        private AuctionListingState state = AuctionListingState.ACTIVE;
        private UUID buyer;
        private UUID operation;

        private ModelListing(UUID listingId) {
            this.listingId = listingId;
        }
    }
}
