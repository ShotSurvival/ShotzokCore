package com.shotzok.economy.money.persistence;

import static com.shotzok.economy.money.persistence.MoneyTestFixture.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.economy.auction.AuctionPreparedListing;
import com.shotzok.economy.auction.AuctionPurchaseRequest;
import com.shotzok.economy.auction.AuctionStorageStatus;
import com.shotzok.economy.bank.PaymentTax;
import com.shotzok.economy.money.MoneyActivity;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.MoneyMetadata;
import com.shotzok.economy.money.MoneySystemAccount;
import com.shotzok.economy.money.MoneyTransactionReason;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** The staff analytics aggregates: exact sums per reason, bounded windows, and never a write. */
@Timeout(60)
class MoneyAnalyticsQueryTest {
    private static final Instant NOW = MoneyTestFixture.NOW;
    private static final UUID SELLER_ONE = new UUID(0xA7L, 1);
    private static final UUID SELLER_TWO = new UUID(0xA7L, 2);
    private static final UUID AUCTIONEER = new UUID(0xA7L, 3);

    @TempDir Path root;

    @Test
    void activityIsSummedPerReasonInsideTheWindowAndNeverWritten() throws Exception {
        MutableClock clock = new MutableClock(NOW);
        try (MoneyTestFixture fixture = MoneyTestFixture.withClock(root, clock)) {
            assertTrue(fixture.start().storageHealthy());
            SQLiteMoneyService service = fixture.service();
            assertTrue(await(service.configureBankTax(500)));

            sell(service, SELLER_ONE, 10_000);
            sell(service, SELLER_TWO, 5_000);
            sell(service, SELLER_ONE, 3_000);
            auctionSale(service, AUCTIONEER, SELLER_ONE, "12.34");
            assertTrue(await(service.transfer(UUID.randomUUID(), SELLER_ONE, SELLER_TWO,
                    MoneyAmount.ofCents(1_000), MoneyMetadata.empty())).applied());
            PaymentTax taxed = PaymentTax.calculate(MoneyAmount.ofCents(2_000), 300);
            assertTrue(await(service.applyBalanced(UUID.randomUUID(), MoneyTransactionReason.TAXED_PLAYER_TRANSFER,
                    taxed.postings(SELLER_TWO, SELLER_ONE), MoneyMetadata.empty())).applied());

            long supplyBeforeTax = await(service.playerMoneySupplyCents());
            assertEquals(18_000L - 60L, supplyBeforeTax, "Sell adds Money; the /pay tax burns 60");

            clock.advance(Duration.ofDays(1).plusHours(1));
            await(service.sweepBankTax(0, 100));

            long[] before = counts(fixture);
            MoneyActivity sameMoment = await(service.activity(NOW.minus(Duration.ofHours(1)),
                    NOW.plus(Duration.ofHours(1)), 5));
            assertEquals(18_000L, sameMoment.sellCents());
            assertEquals(3L, sameMoment.sellCount());
            assertEquals(1_234L, sameMoment.auctionCents());
            assertEquals(1L, sameMoment.auctionCount());
            assertEquals(60L, sameMoment.paymentTaxCents());
            assertEquals(1_000L + 1_940L, sameMoment.transferCents(), "what recipients received");
            assertEquals(2L, sameMoment.transferCount());
            assertEquals(0L, sameMoment.bankTaxCents());
            assertEquals(List.of(new MoneyActivity.Seller(SELLER_ONE, 13_000), new MoneyActivity.Seller(SELLER_TWO, 5_000)),
                    sameMoment.topSellers());
            assertEquals(1, await(service.activity(NOW.minusSeconds(60), NOW.plusSeconds(60), 1)).topSellers().size());
            var insights = await(service.insights(NOW.minusSeconds(3600), NOW.plusSeconds(3600), NOW.minusSeconds(7200), NOW.minusSeconds(3600)));
            assertEquals(18_000, insights.createdCents()); assertEquals(60, insights.destroyedCents());
            assertEquals(1, insights.market().size()); assertEquals("minecraft:diamond", insights.market().getFirst().material());
            assertEquals(1_234.0, insights.market().getFirst().unitCents()); assertNull(insights.market().getFirst().previousUnitCents());

            MoneyActivity nextDay = await(service.activity(NOW.plus(Duration.ofHours(1)), NOW.plus(Duration.ofDays(2)), 5));
            long burned = fixture.queryLong("""
                    SELECT COALESCE(SUM(entry.delta_cents), 0) FROM money_ledger_entries entry
                    JOIN money_accounts account ON account.account_id = entry.account_id
                    WHERE account.system_code = 'bank_tax_sink' AND entry.delta_cents > 0""");
            assertTrue(burned > 0L, "a day of 5% bank tax was collected");
            assertEquals(burned, nextDay.bankTaxCents());
            assertEquals(0L, nextDay.sellCents());
            assertEquals(List.of(), nextDay.topSellers());
            assertEquals(supplyBeforeTax - burned, await(service.playerMoneySupplyCents()));

            assertEquals(0L, await(service.activity(NOW, NOW, 5)).sellCents(), "the end is exclusive");
            assertEquals(18_000L, await(service.activity(NOW, NOW.plusMillis(1), 0)).sellCents(), "the start is inclusive");

            assertEquals(List.of(before[0], before[1], before[2], before[3]),
                    List.of(counts(fixture)[0], counts(fixture)[1], counts(fixture)[2], counts(fixture)[3]),
                    "analytics reads add no transaction, attempt, ledger or audit row");
            assertTrue(await(service.reconciliationReport()).healthy());
        }
    }

    @Test
    void queriesAreRefusedOnceMoneyStopsServing() throws Exception {
        try (MoneyTestFixture fixture = MoneyTestFixture.ready(root)) {
            fixture.start();
            fixture.shutdown();
            assertThrows(ExecutionException.class, () -> await(fixture.service().playerMoneySupplyCents()));
            assertThrows(ExecutionException.class, () -> await(fixture.service().activity(NOW, NOW, 1)));
        }
    }

    private static long[] counts(MoneyTestFixture fixture) throws Exception {
        return new long[] {
                fixture.queryLong("SELECT COUNT(*) FROM money_transactions"),
                fixture.queryLong("SELECT COUNT(*) FROM money_transaction_attempts"),
                fixture.queryLong("SELECT COUNT(*) FROM money_ledger_entries"),
                fixture.queryLong("SELECT COUNT(*) FROM money_audit_metadata")
        };
    }

    private static void sell(SQLiteMoneyService service, UUID player, long cents) throws Exception {
        assertTrue(await(service.credit(UUID.randomUUID(), player, MoneySystemAccount.SELL_SOURCE,
                MoneyAmount.ofCents(cents), MoneyTransactionReason.SELL, MoneyMetadata.empty())).applied());
    }

    private static void auctionSale(SQLiteMoneyService service, UUID seller, UUID buyer, String price) throws Exception {
        UUID listing = UUID.randomUUID();
        byte[] item = ("analytics-item-" + listing).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(item);
        Instant created = NOW.minusSeconds(60);
        assertEquals(AuctionStorageStatus.APPLIED, await(service.prepare(new AuctionPreparedListing(listing, seller,
                MoneyAmount.parse(price), "minecraft:diamond", 1, 1, 1, item, hash, created,
                created.plusSeconds(86_400)), 5)).status());
        assertEquals(AuctionStorageStatus.APPLIED, await(service.activate(listing, hash)).status());
        assertEquals(AuctionStorageStatus.APPLIED, await(service.purchase(
                new AuctionPurchaseRequest(UUID.randomUUID(), listing, 1, buyer))).status());
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
