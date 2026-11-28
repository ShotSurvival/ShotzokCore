package com.shotzok.economy.money.persistence;

import com.shotzok.economy.bank.*;
import com.shotzok.economy.money.*;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static com.shotzok.economy.money.persistence.MoneyTestFixture.await;

class CashPersistenceTest {
    @TempDir Path root;

    @Test void versionedDiscordReviewRejectsStaleAndDuplicateActionsWithoutChangingCashBacking() throws Exception {
        try (var fixture = MoneyTestFixture.ready(root)) {
            fixture.start(); var service = fixture.service(); UUID owner = UUID.randomUUID(); fund(service, owner, 1_000_000);
            var token = CashToken.issue(100_000, 1); var issue = plan(owner, CashPlan.Kind.WITHDRAW, List.of(), List.of(token));
            await(service.prepareCash(issue)); await(service.completeCash(issue.operation(), owner, issue.hash()));
            long id = await(service.flagCash(token, "DUPLICATE", "Test duplicate"));
            var entry = await(service.cashCases(0, 1)).getFirst();
            assertTrue(await(service.reviewCash(id, entry.updatedAtMillis(), owner.toString(), "ASSIGN", "Discord claim")));
            assertFalse(await(service.reviewCash(id, entry.updatedAtMillis(), owner.toString(), "RESOLVE", "Stale click")));
            var changed = await(service.cashCases(0, 1)).getFirst(); assertEquals("INVESTIGATING", changed.status()); assertTrue(changed.frozen());
            assertTrue(await(service.reviewCash(id, changed.updatedAtMillis(), owner.toString(), "RESOLVE", "Close investigation")));
            assertTrue(await(service.cashCases(0, 1)).getFirst().frozen());
            assertTrue(await(service.reconciliationReport()).healthy());
        }
    }

    @Test void buyingWithOneBillLeavesTheOtherStackClaimsSpendableAndOnlyChangeInBank() throws Exception {
        try (var fixture = MoneyTestFixture.ready(root)) {
            fixture.start(); var service = fixture.service(); UUID player = UUID.randomUUID(); fund(service, player, 5_300_000);
            var bills = java.util.stream.IntStream.range(0, 53).mapToObj(i -> CashToken.issue(100_000, 1)).toList();
            var withdraw = plan(player, CashPlan.Kind.WITHDRAW, List.of(), bills); await(service.prepareCash(withdraw)); await(service.completeCash(withdraw.operation(), player, withdraw.hash()));
            var checkout = new CashCheckout(UUID.randomUUID(), player, CashCheckout.Kind.SHOP, 50_000, "STONE", 1, null, 0);
            var purchase = new CashPlan(checkout.cashOperation(), player, CashPlan.Kind.CHECKOUT, bills.subList(0, 1), List.of(), new byte[]{1}, new byte[]{2}, checkout);
            assertTrue(await(service.prepareCash(purchase)).prepared());
            assertEquals(CashResult.State.COMPLETED, await(service.completeCash(purchase.operation(), player, purchase.hash())).state());
            assertEquals(50_000, await(service.balance(player)).balance().orElseThrow().cents());
            var remainder = plan(player, CashPlan.Kind.DEPOSIT, bills.subList(1, 53), List.of());
            assertTrue(await(service.prepareCash(remainder)).prepared()); await(service.completeCash(remainder.operation(), player, remainder.hash()));
            assertEquals(5_250_000, await(service.balance(player)).balance().orElseThrow().cents());
            assertTrue(await(service.reconciliationReport()).healthy());
        }
    }

    @Test void physicalStackCanBePartitionedAndDepositedIndependentlyWithoutReissuingItsBills() throws Exception {
        try (var fixture = MoneyTestFixture.ready(root)) {
            fixture.start(); var service = fixture.service(); UUID owner = UUID.randomUUID(), buyer = UUID.randomUUID();
            fund(service, owner, 10_000_000);
            var bills = java.util.stream.IntStream.range(0, 53).mapToObj(i -> CashToken.issue(100_000, 1)).toList();
            var withdraw = plan(owner, CashPlan.Kind.WITHDRAW, List.of(), bills);
            assertTrue(await(service.prepareCash(withdraw)).prepared()); await(service.completeCash(withdraw.operation(), owner, withdraw.hash()));
            var first = plan(buyer, CashPlan.Kind.DEPOSIT, bills.subList(0, 27), List.of());
            assertTrue(await(service.prepareCash(first)).prepared()); await(service.completeCash(first.operation(), buyer, first.hash()));
            var second = plan(owner, CashPlan.Kind.DEPOSIT, bills.subList(27, 53), List.of());
            assertTrue(await(service.prepareCash(second)).prepared()); await(service.completeCash(second.operation(), owner, second.hash()));
            assertEquals(2_700_000, await(service.balance(buyer)).balance().orElseThrow().cents());
            assertEquals(7_300_000, await(service.balance(owner)).balance().orElseThrow().cents());
            assertFalse(await(service.prepareCash(plan(buyer, CashPlan.Kind.DEPOSIT, bills.subList(0, 1), List.of()))).prepared());
            assertTrue(await(service.reconciliationReport()).healthy()); assertTrue(fixture.restart().storageHealthy());
        }
    }

    @Test void copiedStackCreatesOneCaseAndReturnsAll53BillsOnlyOnce() throws Exception {
        try (var fixture = MoneyTestFixture.ready(root)) {
            fixture.start(); var service = fixture.service(); UUID owner = UUID.randomUUID(), recipient = UUID.randomUUID(); fund(service, owner, 10_000_000);
            var bills = java.util.stream.IntStream.range(0, 53).mapToObj(i -> CashToken.issue(100_000, 1)).toList();
            var withdraw = plan(owner, CashPlan.Kind.WITHDRAW, List.of(), bills);
            await(service.prepareCash(withdraw)); await(service.completeCash(withdraw.operation(), owner, withdraw.hash()));
            long id = await(service.flagCashStack(bills, "DUPLICATE", "Observed in two locations"));
            assertEquals(id, await(service.flagCashStack(bills.subList(20, 53), "DUPLICATE", "Same incident after splitting")));
            assertEquals(1, await(service.cashCases(0, 100)).size()); assertEquals(1, await(service.cashNotifications()).size());
            var entry = await(service.cashCases(0, 1)).getFirst(); assertEquals(5_300_000, entry.valueCents());
            UUID operation = UUID.randomUUID();
            assertEquals(CashResult.State.COMPLETED, await(service.resolveCash(id, entry.updatedAtMillis(), operation, recipient, "admin", "REISSUE", "Original value restored")).state());
            assertEquals(CashResult.State.COMPLETED, await(service.resolveCash(id, entry.updatedAtMillis(), operation, recipient, "admin", "REISSUE", "Original value restored")).state());
            assertEquals(5_300_000, await(service.balance(recipient)).balance().orElseThrow().cents());
            assertFalse(await(service.prepareCash(plan(owner, CashPlan.Kind.DEPOSIT, bills, List.of()))).prepared());
            assertTrue(await(service.reconciliationReport()).healthy()); assertTrue(fixture.restart().storageHealthy());
        }
    }

    @Test void caseFiltersNotesAndConfirmedClosurePreserveFinancialHoldsAndRejectStaleDecisions() throws Exception {
        try (var fixture = MoneyTestFixture.ready(root)) {
            fixture.start(); var service = fixture.service(); UUID owner = UUID.randomUUID(); fund(service, owner, 100_000);
            var bill = CashToken.issue(100_000, 1); var withdraw = plan(owner, CashPlan.Kind.WITHDRAW, List.of(), List.of(bill));
            await(service.prepareCash(withdraw)); await(service.completeCash(withdraw.operation(), owner, withdraw.hash()));
            long id = await(service.flagCash(bill, "DUPLICATE", "Two copies"));
            var original = await(service.cashCases(0, 10, "OPEN")).getFirst();
            assertEquals(id, await(service.cashCases(0, 10, "PENDING")).getFirst().id());
            await(service.reviewCash(id, "reviewer", "NOTE", "Checking the evidence"));
            var noted = await(service.cashCases(0, 10, "OPEN")).getFirst(); assertEquals("", noted.reviewer());
            assertEquals("Two copies", noted.detectionEvidence()); assertEquals("Checking the evidence", noted.latestEvidence());
            assertEquals("STALE_CASE", await(service.resolveCash(id, original.updatedAtMillis(), UUID.randomUUID(), null, "admin", "RESOLVE", "Case reviewed")).failureCode());
            await(service.reviewCash(id, "reviewer", "ASSIGN", "Assigned"));
            assertTrue(await(service.cashCases(0, 10, "OPEN")).isEmpty());
            var assigned = await(service.cashCases(0, 10, "INVESTIGATING")).getFirst();
            assertEquals(id, await(service.cashCases(0, 10, "PENDING")).getFirst().id());
            assertEquals(CashResult.State.COMPLETED, await(service.resolveCash(id, assigned.updatedAtMillis(), UUID.randomUUID(), null, "admin", "RESOLVE", "Case reviewed")).state());
            var closed = await(service.cashCases(0, 10, "CLOSED")).getFirst(); assertTrue(closed.frozen());
            assertTrue(await(service.cashCases(0, 10, "PENDING")).isEmpty());
            assertEquals("CASH_FROZEN", await(service.prepareCash(plan(owner, CashPlan.Kind.DEPOSIT, List.of(bill), List.of()))).failureCode());
            assertTrue(await(service.reconciliationReport()).healthy());
        }
    }

    @Test void forgedMemberDoesNotFreezeARealBillAlongsideAnAuthenticStack() throws Exception {
        try (var fixture = MoneyTestFixture.ready(root)) {
            fixture.start(); var service = fixture.service(); UUID owner = UUID.randomUUID(); fund(service, owner, 200_000);
            var a = CashToken.issue(100_000, 1); var b = CashToken.issue(100_000, 1);
            var withdraw = plan(owner, CashPlan.Kind.WITHDRAW, List.of(), List.of(a, b)); await(service.prepareCash(withdraw)); await(service.completeCash(withdraw.operation(), owner, withdraw.hash()));
            var forged = new CashToken(b.serial(), b.denominationCents(), 1, "0".repeat(64));
            await(service.flagCashStack(List.of(a, forged), "DUPLICATE", "One authentic and one forged observation"));
            assertEquals(100_000, await(service.cashCases(0, 1)).getFirst().valueCents());
            var deposit = plan(owner, CashPlan.Kind.DEPOSIT, List.of(b), List.of()); assertTrue(await(service.prepareCash(deposit)).prepared());
            assertEquals(CashResult.State.COMPLETED, await(service.completeCash(deposit.operation(), owner, deposit.hash())).state());
        }
    }

    @Test void withdrawalAndDepositKeepBackingAndReplayAcrossRestart() throws Exception {
        try (var fixture = MoneyTestFixture.ready(root)) {
            fixture.start(); var service = fixture.service(); UUID owner = UUID.randomUUID(); fund(service, owner, 1_000_000);
            var token = CashToken.issue(100_000, 3);
            var issue = plan(owner, CashPlan.Kind.WITHDRAW, List.of(), List.of(token));
            assertEquals(CashResult.State.PREPARED, await(service.prepareCash(issue)).state());
            assertEquals(700_000, await(service.balance(owner)).balance().orElseThrow().cents());
            assertEquals(CashResult.State.PREPARED, await(service.prepareCash(issue)).state());
            assertEquals("BUSY", await(service.prepareCash(plan(owner, CashPlan.Kind.WITHDRAW, List.of(), List.of(CashToken.issue(100_000, 1))))).failureCode());
            assertTrue(fixture.restart().storageHealthy()); service = fixture.service();
            assertArrayEquals(issue.encode(), await(service.pendingCash(owner)).orElseThrow().encode());
            assertEquals(CashResult.State.COMPLETED, await(service.completeCash(issue.operation(), owner, issue.hash())).state());
            UUID recipient = UUID.randomUUID();
            var deposit = plan(recipient, CashPlan.Kind.DEPOSIT, List.of(token), List.of());
            assertEquals(CashResult.State.PREPARED, await(service.prepareCash(deposit)).state());
            assertEquals(0, await(service.balance(recipient)).balance().orElseThrow().cents());
            assertEquals(CashResult.State.COMPLETED, await(service.completeCash(deposit.operation(), recipient, deposit.hash())).state());
            assertEquals(CashResult.State.COMPLETED, await(service.completeCash(deposit.operation(), recipient, deposit.hash())).state());
            assertEquals(300_000, await(service.balance(recipient)).balance().orElseThrow().cents());
            assertEquals(0, fixture.queryLong("SELECT balance_cents FROM money_balance_projection p JOIN money_accounts a USING(account_id) WHERE a.system_code = 'cash_backing'"));
            assertTrue(await(service.reconciliationReport()).healthy());
        }
    }

    @Test void concurrentCopiesCannotBothReserveAndSpentReuseOpensCase() throws Exception {
        try (var fixture = MoneyTestFixture.ready(root)) {
            fixture.start(); var service = fixture.service(); UUID owner = UUID.randomUUID(); fund(service, owner, 1_000_000);
            var token = CashToken.issue(100_000, 1); var issue = plan(owner, CashPlan.Kind.WITHDRAW, List.of(), List.of(token));
            await(service.prepareCash(issue)); await(service.completeCash(issue.operation(), owner, issue.hash()));
            var one = plan(UUID.randomUUID(), CashPlan.Kind.DEPOSIT, List.of(token), List.of());
            var two = plan(UUID.randomUUID(), CashPlan.Kind.DEPOSIT, List.of(token), List.of());
            var a = service.prepareCash(one); var b = service.prepareCash(two);
            assertTrue(await(a).prepared()); assertFalse(await(b).prepared());
            assertEquals(CashResult.State.FROZEN, await(service.completeCash(one.operation(), one.player(), one.hash())).state());
            assertEquals(0, await(service.balance(one.player())).balance().orElseThrow().cents());
            var review = await(service.cashCases(0, 1)).getFirst();
            assertEquals(CashResult.State.COMPLETED, await(service.resolveCash(review.id(), review.updatedAtMillis(), UUID.randomUUID(), null,
                    "admin", "RELEASE", "Verified original pending transfer after review")).state());
            await(service.completeCash(one.operation(), one.player(), one.hash()));
            assertFalse(await(service.prepareCash(two)).prepared());
            var cases = await(service.cashCases(0, 20)); assertEquals(1, cases.size()); assertTrue(cases.getFirst().frozen());
            assertEquals(100_000, await(service.balance(one.player())).balance().orElseThrow().cents());
            assertEquals(0, await(service.balance(two.player())).balance().orElseThrow().cents());
        }
    }

    @Test void forgedAuthenticationCannotFreezeCashButConfirmedDuplicateFreezesRebundledDescendants() throws Exception {
        try (var fixture = MoneyTestFixture.ready(root)) {
            fixture.start(); var service = fixture.service(); UUID owner = UUID.randomUUID(); fund(service, owner, 1_000_000);
            var original = CashToken.issue(100_000, 4); var issue = plan(owner, CashPlan.Kind.WITHDRAW, List.of(), List.of(original));
            await(service.prepareCash(issue)); await(service.completeCash(issue.operation(), owner, issue.hash()));
            var forged = new CashToken(original.serial(), 100_000, 4, "0".repeat(64));
            assertEquals(0, await(service.flagCash(forged, "DUPLICATE", "Forged observation")));
            var left = CashToken.issue(100_000, 2); var right = CashToken.issue(100_000, 2);
            var split = plan(owner, CashPlan.Kind.REBUNDLE, List.of(original), List.of(left, right));
            assertTrue(await(service.prepareCash(split)).prepared());
            await(service.completeCash(split.operation(), owner, split.hash()));
            assertTrue(await(service.flagCash(original, "DUPLICATE", "Two independently observed copies")) > 0);
            assertEquals("CASH_FROZEN", await(service.prepareCash(plan(owner, CashPlan.Kind.DEPOSIT, List.of(left), List.of()))).failureCode());
            assertEquals(400_000, fixture.queryLong("SELECT balance_cents FROM money_balance_projection p JOIN money_accounts a USING(account_id) WHERE a.system_code = 'cash_backing'"));
        }
    }

    @Test void checkoutConvertsCashPaysOnceAndLeavesChangeAcrossRestart() throws Exception {
        try (var fixture = MoneyTestFixture.ready(root)) {
            fixture.start(); var service = fixture.service(); UUID player = UUID.randomUUID(); fund(service, player, 1_000_000);
            var token = CashToken.issue(100_000, 3); var issue = plan(player, CashPlan.Kind.WITHDRAW, List.of(), List.of(token));
            await(service.prepareCash(issue)); await(service.completeCash(issue.operation(), player, issue.hash()));
            var checkout = new CashCheckout(UUID.randomUUID(), player, CashCheckout.Kind.SHOP, 250_000, "STONE", 64, null, 0);
            var plan = new CashPlan(checkout.cashOperation(), player, CashPlan.Kind.CHECKOUT, List.of(token), List.of(), new byte[]{1}, new byte[]{2}, checkout);
            assertTrue(await(service.prepareCash(plan)).prepared());
            assertFalse(await(service.checkoutRecorded(checkout.operation())));
            assertTrue(fixture.restart().storageHealthy()); service = fixture.service();
            assertEquals(checkout, await(service.pendingCash(player)).orElseThrow().checkout());
            assertEquals(CashResult.State.COMPLETED, await(service.completeCash(plan.operation(), player, plan.hash())).state());
            var payment = checkout.shopRequest();
            assertTrue(await(service.debit(payment.transactionId(), player, MoneySystemAccount.MONEY_SHOP_SINK,
                    MoneyAmount.ofCents(checkout.priceCents()), payment.reason(), payment.metadata())).applied());
            assertEquals(750_000, await(service.balance(player)).balance().orElseThrow().cents());
            assertTrue(await(service.checkoutRecorded(checkout.operation())));
            assertTrue(await(service.reconciliationReport()).healthy());
            assertTrue(fixture.restart().storageHealthy());
        }
    }

    @Test void auctionCashSettlementCreatesExactlyOneDeliveryAndCreditsSeller() throws Exception {
        try (var fixture = MoneyTestFixture.ready(root)) {
            fixture.start(); var service = fixture.service(); UUID buyer = UUID.randomUUID(), seller = UUID.randomUUID(), listing = UUID.randomUUID();
            fund(service, buyer, 300_000);
            byte[] item = {3, 4, 5}; var now = MoneyTestFixture.NOW;
            await(service.prepare(new com.shotzok.economy.auction.AuctionPreparedListing(listing, seller, MoneyAmount.ofCents(250_000),
                    "minecraft:diamond", 1, 1, 1, item, CashToken.sha256(item), now.minusSeconds(60), now.plusSeconds(3600)), 5));
            await(service.activate(listing, CashToken.sha256(item)));
            var token = CashToken.issue(100_000, 3); var issue = plan(buyer, CashPlan.Kind.WITHDRAW, List.of(), List.of(token));
            await(service.prepareCash(issue)); await(service.completeCash(issue.operation(), buyer, issue.hash()));
            var checkout = new CashCheckout(UUID.randomUUID(), buyer, CashCheckout.Kind.AUCTION, 250_000, "", 0, listing, 1);
            var plan = new CashPlan(checkout.cashOperation(), buyer, CashPlan.Kind.CHECKOUT, List.of(token), List.of(), new byte[]{1}, new byte[]{2}, checkout);
            await(service.prepareCash(plan));
            assertEquals(CashResult.State.COMPLETED, await(service.completeCash(plan.operation(), buyer, plan.hash())).state());
            var replay = await(service.purchase(checkout.auctionRequest()));
            assertEquals(com.shotzok.economy.auction.AuctionStorageStatus.ALREADY_APPLIED, replay.status());
            assertEquals(1, await(service.claims(buyer, 10)).size());
            assertEquals(50_000, await(service.balance(buyer)).balance().orElseThrow().cents());
            assertEquals(250_000, await(service.balance(seller)).balance().orElseThrow().cents());
            assertTrue(fixture.restart().storageHealthy());
        }
    }

    @Test void reissueConsumesFrozenBackingOnceAndOldCopiesStayInvalid() throws Exception {
        try (var fixture = MoneyTestFixture.ready(root)) {
            fixture.start(); var service = fixture.service(); UUID player = UUID.randomUUID(); fund(service, player, 1_000_000);
            var token = CashToken.issue(100_000, 3); var issue = plan(player, CashPlan.Kind.WITHDRAW, List.of(), List.of(token));
            await(service.prepareCash(issue)); await(service.completeCash(issue.operation(), player, issue.hash()));
            long id = await(service.flagCash(token, "DUPLICATE", "Two copies observed"));
            var entry = await(service.cashCases(0, 1)).getFirst(); UUID operation = UUID.randomUUID(), recipient = UUID.randomUUID();
            assertEquals("STALE_CASE", await(service.resolveCash(id, entry.updatedAtMillis() - 1, operation, recipient, "admin", "REISSUE", "Reviewed evidence")).failureCode());
            assertEquals(CashResult.State.COMPLETED, await(service.resolveCash(id, entry.updatedAtMillis(), operation, recipient, "admin", "REISSUE", "Reviewed evidence")).state());
            assertEquals(CashResult.State.COMPLETED, await(service.resolveCash(id, entry.updatedAtMillis(), operation, recipient, "admin", "REISSUE", "Reviewed evidence")).state());
            assertEquals("CONFLICTING_IDEMPOTENCY_KEY", await(service.resolveCash(id, entry.updatedAtMillis(), operation, player, "admin", "REISSUE", "Reviewed evidence")).failureCode());
            assertEquals(300_000, await(service.balance(recipient)).balance().orElseThrow().cents());
            assertFalse(await(service.prepareCash(plan(player, CashPlan.Kind.DEPOSIT, List.of(token), List.of()))).prepared());
            assertTrue(await(service.reconciliationReport()).healthy());
            assertTrue(fixture.restart().storageHealthy());
        }
    }

    @Test void webhookAcknowledgementCannotHideNewEvidenceAtTheSameClockInstant() throws Exception {
        try (var fixture = MoneyTestFixture.ready(root)) {
            fixture.start(); var service = fixture.service(); UUID player = UUID.randomUUID(); fund(service, player, 1_000_000);
            var token = CashToken.issue(100_000, 1); var issue = plan(player, CashPlan.Kind.WITHDRAW, List.of(), List.of(token));
            await(service.prepareCash(issue)); await(service.completeCash(issue.operation(), player, issue.hash()));
            long id = await(service.flagCash(token, "DUPLICATE", "First evidence")); var first = await(service.cashNotifications()).getFirst();
            await(service.flagCash(token, "DUPLICATE", "Second evidence"));
            await(service.acknowledgeCashNotification(id, first.updatedAtMillis()));
            assertEquals("Second evidence", await(service.cashNotifications()).getFirst().latestEvidence());
        }
    }

    @Test void pendingDepositReservesCreditCapacityAgainstConcurrentIncomingPayments() throws Exception {
        try (var fixture = MoneyTestFixture.ready(root)) {
            fixture.start(); var service = fixture.service(); UUID owner = UUID.randomUUID(), recipient = UUID.randomUUID();
            fund(service, owner, 100_000);
            for (int i = 0; i < 9; i++) fund(service, recipient, 1_000_000_000);
            fund(service, recipient, 999_900_000); // $1,000 of capacity remains.
            var token = CashToken.issue(100_000, 1); var issue = plan(owner, CashPlan.Kind.WITHDRAW, List.of(), List.of(token));
            await(service.prepareCash(issue)); await(service.completeCash(issue.operation(), owner, issue.hash()));
            var deposit = plan(recipient, CashPlan.Kind.DEPOSIT, List.of(token), List.of());
            assertTrue(await(service.prepareCash(deposit)).prepared());
            var credit = await(service.credit(UUID.randomUUID(), recipient, MoneySystemAccount.ADMIN_ADJUSTMENTS,
                    MoneyAmount.ofCents(1), MoneyTransactionReason.ADMIN_ADJUSTMENT, MoneyMetadata.empty()));
            assertEquals(MoneyTransactionStatus.BALANCE_LIMIT_EXCEEDED, credit.status());
            assertEquals(CashResult.State.COMPLETED, await(service.completeCash(deposit.operation(), recipient, deposit.hash())).state());
            assertEquals(MoneyTestFixture.MAXIMUM_BALANCE_CENTS, await(service.balance(recipient)).balance().orElseThrow().cents());
            assertTrue(await(service.reconciliationReport()).healthy());
        }
    }

    private static CashPlan plan(UUID player, CashPlan.Kind kind, List<CashToken> in, List<CashToken> out) {
        return new CashPlan(UUID.randomUUID(), player, kind, in, out, new byte[]{1}, new byte[]{2});
    }
    private static void fund(SQLiteMoneyService service, UUID player, long cents) throws Exception {
        assertTrue(await(service.credit(UUID.randomUUID(), player, MoneySystemAccount.ADMIN_ADJUSTMENTS,
                MoneyAmount.ofCents(cents), MoneyTransactionReason.ADMIN_ADJUSTMENT, MoneyMetadata.empty())).applied());
    }
}
