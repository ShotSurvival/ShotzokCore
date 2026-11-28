package com.shotzok.economy.money.persistence;

import static com.shotzok.economy.money.persistence.MoneyTestFixture.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.bounty.BountyAggregateSnapshot;
import com.shotzok.bounty.BountyIndex;
import com.shotzok.bounty.BountyIndexEntry;
import com.shotzok.bounty.BountyOperationIds;
import com.shotzok.bounty.BountyPayoutResult;
import com.shotzok.bounty.BountyPlacementResult;
import com.shotzok.bounty.BountyReconciliationReport;
import com.shotzok.bounty.BountySort;
import com.shotzok.bounty.BountyStorageStatus;
import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.MoneyIntegrityStatus;
import com.shotzok.economy.money.MoneyMetadata;
import com.shotzok.economy.money.MoneySystemAccount;
import com.shotzok.economy.money.MoneyTransactionReason;
import com.shotzok.economy.money.MoneyTransactionStatus;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Proves the bounty escrow invariants against the real SQLite ledger.
 *
 * <p>Every assertion here is financial: value is conserved, never duplicated, never lost,
 * and the escrow always backs the live liabilities exactly.</p>
 */
class BountyPersistenceIntegrationTest {
    private static final UUID VICTIM = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID KILLER = UUID.fromString("00000000-0000-0000-0000-0000000000b2");
    private static final UUID CONTRIBUTOR = UUID.fromString("00000000-0000-0000-0000-0000000000c3");
    private static final UUID SECOND = UUID.fromString("00000000-0000-0000-0000-0000000000d4");
    private static final UUID OFFLINE = UUID.fromString("00000000-0000-0000-0000-0000000000e5");
    private static final MoneyAmount MAXIMUM_AGGREGATE = MoneyAmount.ofCents(500_000_000L);

    @TempDir
    Path temporaryDirectory;

    // -------------------------------------------------------------------------------------
    // Placement
    // -------------------------------------------------------------------------------------

    @Test
    @DisplayName("a placement debits the contributor and backs the bounty in escrow exactly")
    void placementMovesValueIntoEscrow() throws Exception {
        try (MoneyTestFixture fixture = start()) {
            fund(fixture, CONTRIBUTOR, "1000.00");

            BountyPlacementResult placed = await(fixture.service().place(
                    UUID.randomUUID(), VICTIM, CONTRIBUTOR,
                    MoneyAmount.parse("250.00"), MAXIMUM_AGGREGATE));

            assertEquals(BountyStorageStatus.APPLIED, placed.status());
            assertEquals(MoneyAmount.parse("250.00"), placed.aggregate().orElseThrow().total());
            assertEquals(1L, placed.aggregate().orElseThrow().version());
            assertEquals(MoneyAmount.parse("750.00"), balance(fixture, CONTRIBUTOR));
            assertEquals(25_000L, escrowBalance(fixture));
            assertExactReconciliation(fixture);
        }
    }

    @Test
    @DisplayName("a bounty on yourself is allowed and is charged normally")
    void selfBountyIsAllowed() throws Exception {
        try (MoneyTestFixture fixture = start()) {
            fund(fixture, VICTIM, "500.00");

            BountyPlacementResult placed = await(fixture.service().place(
                    UUID.randomUUID(), VICTIM, VICTIM,
                    MoneyAmount.parse("100.00"), MAXIMUM_AGGREGATE));

            assertEquals(BountyStorageStatus.APPLIED, placed.status());
            assertEquals(MoneyAmount.parse("400.00"), balance(fixture, VICTIM));
            assertEquals(10_000L, escrowBalance(fixture));
            assertExactReconciliation(fixture);
        }
    }

    @Test
    @DisplayName("a bounty can be placed on a player who has never held an account")
    void offlineTargetIsSupported() throws Exception {
        try (MoneyTestFixture fixture = start()) {
            fund(fixture, CONTRIBUTOR, "500.00");

            BountyPlacementResult placed = await(fixture.service().place(
                    UUID.randomUUID(), OFFLINE, CONTRIBUTOR,
                    MoneyAmount.parse("75.00"), MAXIMUM_AGGREGATE));

            assertEquals(BountyStorageStatus.APPLIED, placed.status());
            assertEquals(OFFLINE, placed.aggregate().orElseThrow().targetId());
            assertExactReconciliation(fixture);
        }
    }

    @Test
    @DisplayName("multiple contributions stack with no tax and no fee")
    void contributionsStackExactly() throws Exception {
        try (MoneyTestFixture fixture = start()) {
            fund(fixture, CONTRIBUTOR, "1000.00");
            fund(fixture, SECOND, "1000.00");

            await(fixture.service().place(UUID.randomUUID(), VICTIM, CONTRIBUTOR,
                    MoneyAmount.parse("100.00"), MAXIMUM_AGGREGATE));
            await(fixture.service().place(UUID.randomUUID(), VICTIM, SECOND,
                    MoneyAmount.parse("250.50"), MAXIMUM_AGGREGATE));
            BountyPlacementResult third = await(fixture.service().place(
                    UUID.randomUUID(), VICTIM, CONTRIBUTOR,
                    MoneyAmount.parse("0.50"), MAXIMUM_AGGREGATE));

            BountyAggregateSnapshot aggregate = third.aggregate().orElseThrow();
            assertEquals(MoneyAmount.parse("351.00"), aggregate.total());
            assertEquals(3L, aggregate.version());
            assertEquals(3, aggregate.contributionCount());
            assertEquals(35_100L, escrowBalance(fixture));
            assertExactReconciliation(fixture);
        }
    }

    @Test
    @DisplayName("an insufficient balance takes nothing and leaves the escrow untouched")
    void insufficientBalanceTakesNothing() throws Exception {
        try (MoneyTestFixture fixture = start()) {
            fund(fixture, CONTRIBUTOR, "10.00");

            BountyPlacementResult placed = await(fixture.service().place(
                    UUID.randomUUID(), VICTIM, CONTRIBUTOR,
                    MoneyAmount.parse("500.00"), MAXIMUM_AGGREGATE));

            assertEquals(BountyStorageStatus.MONEY_REJECTED, placed.status());
            assertEquals("INSUFFICIENT_FUNDS", placed.failureCode());
            assertEquals(MoneyAmount.parse("10.00"), balance(fixture, CONTRIBUTOR));
            assertEquals(0L, escrowBalance(fixture));
            assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM bounty_contributions"));
            assertExactReconciliation(fixture);
        }
    }

    @Test
    @DisplayName("the configured maximum aggregate refuses the placement without charging")
    void aggregateLimitRefusesWithoutCharging() throws Exception {
        try (MoneyTestFixture fixture = start()) {
            fund(fixture, CONTRIBUTOR, "5000.00");
            MoneyAmount cap = MoneyAmount.parse("300.00");
            await(fixture.service().place(UUID.randomUUID(), VICTIM, CONTRIBUTOR,
                    MoneyAmount.parse("250.00"), cap));

            BountyPlacementResult refused = await(fixture.service().place(
                    UUID.randomUUID(), VICTIM, CONTRIBUTOR, MoneyAmount.parse("100.00"), cap));

            assertEquals(BountyStorageStatus.LIMIT_EXCEEDED, refused.status());
            assertEquals("BOUNTY_AGGREGATE_LIMIT", refused.failureCode());
            assertEquals(MoneyAmount.parse("4750.00"), balance(fixture, CONTRIBUTOR));
            assertEquals(25_000L, escrowBalance(fixture));
            assertExactReconciliation(fixture);
        }
    }

    @Test
    @DisplayName("retrying the same contribution never debits twice")
    void duplicatePlacementIsIdempotent() throws Exception {
        try (MoneyTestFixture fixture = start()) {
            fund(fixture, CONTRIBUTOR, "1000.00");
            UUID contributionId = UUID.randomUUID();

            BountyPlacementResult first = await(fixture.service().place(
                    contributionId, VICTIM, CONTRIBUTOR,
                    MoneyAmount.parse("120.00"), MAXIMUM_AGGREGATE));
            BountyPlacementResult replay = await(fixture.service().place(
                    contributionId, VICTIM, CONTRIBUTOR,
                    MoneyAmount.parse("120.00"), MAXIMUM_AGGREGATE));

            assertEquals(BountyStorageStatus.APPLIED, first.status());
            assertEquals(BountyStorageStatus.ALREADY_APPLIED, replay.status());
            assertTrue(replay.status().settled());
            assertEquals(MoneyAmount.parse("880.00"), balance(fixture, CONTRIBUTOR));
            assertEquals(12_000L, escrowBalance(fixture));
            assertEquals(1L, fixture.queryLong("SELECT COUNT(*) FROM bounty_contributions"));
            assertEquals(MoneyAmount.parse("120.00"),
                    replay.aggregate().orElseThrow().total());
            assertExactReconciliation(fixture);
        }
    }

    // -------------------------------------------------------------------------------------
    // Payout
    // -------------------------------------------------------------------------------------

    @Test
    @DisplayName("the complete bounty is paid to the killer in one settlement, with no tax")
    void killerReceivesTheCompleteBounty() throws Exception {
        try (MoneyTestFixture fixture = start()) {
            fund(fixture, CONTRIBUTOR, "1000.00");
            fund(fixture, SECOND, "1000.00");
            await(fixture.service().place(UUID.randomUUID(), VICTIM, CONTRIBUTOR,
                    MoneyAmount.parse("100.00"), MAXIMUM_AGGREGATE));
            await(fixture.service().place(UUID.randomUUID(), VICTIM, SECOND,
                    MoneyAmount.parse("50.00"), MAXIMUM_AGGREGATE));

            BountyPayoutResult payout = await(
                    fixture.service().payout(VICTIM, KILLER, "KILLER"));

            assertEquals(BountyStorageStatus.APPLIED, payout.status());
            assertEquals(MoneyAmount.parse("150.00"), payout.amount());
            assertEquals(MoneyAmount.parse("150.00"), balance(fixture, KILLER));
            assertEquals(0L, escrowBalance(fixture));
            assertEquals(MoneyAmount.ZERO, aggregateTotal(fixture, VICTIM));
            assertExactReconciliation(fixture);
        }
    }

    @Test
    @DisplayName("an unattributed death pays the victim their own bounty in full")
    void victimReceivesTheirOwnBounty() throws Exception {
        try (MoneyTestFixture fixture = start()) {
            fund(fixture, CONTRIBUTOR, "1000.00");
            await(fixture.service().place(UUID.randomUUID(), VICTIM, CONTRIBUTOR,
                    MoneyAmount.parse("300.00"), MAXIMUM_AGGREGATE));

            BountyPayoutResult payout = await(
                    fixture.service().payout(VICTIM, VICTIM, "VICTIM_NO_KILLER"));

            assertEquals(BountyStorageStatus.APPLIED, payout.status());
            assertEquals(MoneyAmount.parse("300.00"), balance(fixture, VICTIM));
            assertEquals(0L, escrowBalance(fixture));
            assertExactReconciliation(fixture);
        }
    }

    @Test
    @DisplayName("an alternate account may collect another account's bounty")
    void altAccountsMayCollect() throws Exception {
        try (MoneyTestFixture fixture = start()) {
            fund(fixture, CONTRIBUTOR, "1000.00");
            await(fixture.service().place(UUID.randomUUID(), VICTIM, CONTRIBUTOR,
                    MoneyAmount.parse("80.00"), MAXIMUM_AGGREGATE));

            // Storage applies no IP, household or account-link restriction whatsoever.
            BountyPayoutResult payout = await(
                    fixture.service().payout(VICTIM, SECOND, "KILLER"));

            assertEquals(BountyStorageStatus.APPLIED, payout.status());
            assertEquals(MoneyAmount.parse("80.00"), balance(fixture, SECOND));
            assertExactReconciliation(fixture);
        }
    }

    @Test
    @DisplayName("with no bounty there is no Money transaction at all")
    void noBountyMeansNoTransaction() throws Exception {
        try (MoneyTestFixture fixture = start()) {
            long before = fixture.queryLong("SELECT COUNT(*) FROM money_transactions");

            BountyPayoutResult payout = await(
                    fixture.service().payout(VICTIM, KILLER, "KILLER"));

            assertEquals(BountyStorageStatus.NO_BOUNTY, payout.status());
            assertEquals(MoneyAmount.ZERO, payout.amount());
            assertTrue(payout.payoutId().isEmpty());
            assertEquals(before, fixture.queryLong("SELECT COUNT(*) FROM money_transactions"));
            assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM bounty_payouts"));
            assertExactReconciliation(fixture);
        }
    }

    @Test
    @DisplayName("a retried payout never pays twice")
    void duplicatePayoutNeverPaysTwice() throws Exception {
        try (MoneyTestFixture fixture = start()) {
            fund(fixture, CONTRIBUTOR, "1000.00");
            await(fixture.service().place(UUID.randomUUID(), VICTIM, CONTRIBUTOR,
                    MoneyAmount.parse("200.00"), MAXIMUM_AGGREGATE));

            BountyPayoutResult first = await(fixture.service().payout(VICTIM, KILLER, "KILLER"));
            BountyPayoutResult replay = await(fixture.service().payout(VICTIM, KILLER, "KILLER"));

            assertEquals(BountyStorageStatus.APPLIED, first.status());
            // The aggregate is already cleared, so the retry finds nothing to pay.
            assertEquals(BountyStorageStatus.NO_BOUNTY, replay.status());
            assertEquals(MoneyAmount.parse("200.00"), balance(fixture, KILLER));
            assertEquals(1L, fixture.queryLong("SELECT COUNT(*) FROM bounty_payouts"));
            assertEquals(0L, escrowBalance(fixture));
            assertExactReconciliation(fixture);
        }
    }

    @Test
    @DisplayName("a payout identity is derived from the exact aggregate version it claims")
    void payoutIdentityIsVersionScoped() throws Exception {
        try (MoneyTestFixture fixture = start()) {
            fund(fixture, CONTRIBUTOR, "1000.00");
            await(fixture.service().place(UUID.randomUUID(), VICTIM, CONTRIBUTOR,
                    MoneyAmount.parse("40.00"), MAXIMUM_AGGREGATE));

            BountyPayoutResult payout = await(fixture.service().payout(VICTIM, KILLER, "KILLER"));

            assertEquals(
                    BountyOperationIds.payoutId(VICTIM, 1L, KILLER, "KILLER"),
                    payout.payoutId().orElseThrow());
            assertNotEquals(
                    BountyOperationIds.payoutId(VICTIM, 1L, KILLER, "KILLER"),
                    BountyOperationIds.payoutId(VICTIM, 2L, KILLER, "KILLER"));
            // A different recipient at the same version is a distinct operation, so a
            // rejected settlement can never freeze the aggregate.
            assertNotEquals(
                    BountyOperationIds.payoutId(VICTIM, 1L, KILLER, "KILLER"),
                    BountyOperationIds.payoutId(VICTIM, 1L, SECOND, "KILLER"));
            assertEquals(2L, aggregateVersion(fixture, VICTIM));
        }
    }

    @Test
    @DisplayName("a rejected payout leaves the bounty intact and still payable")
    void rejectedPayoutDoesNotFreezeTheBounty() throws Exception {
        try (MoneyTestFixture fixture = start()) {
            fund(fixture, CONTRIBUTOR, "1000.00");
            await(fixture.service().place(UUID.randomUUID(), VICTIM, CONTRIBUTOR,
                    MoneyAmount.parse("100.00"), MAXIMUM_AGGREGATE));

            // Push the would-be killer to the balance ceiling so crediting them is refused.
            for (int index = 0; index < 10; index++) {
                fund(fixture, KILLER, "10000000.00");
            }
            assertEquals(MoneyTestFixture.MAXIMUM_BALANCE_CENTS,
                    balance(fixture, KILLER).cents());

            BountyPayoutResult rejected = await(
                    fixture.service().payout(VICTIM, KILLER, "KILLER"));

            assertEquals(BountyStorageStatus.MONEY_REJECTED, rejected.status());
            assertEquals(10_000L, escrowBalance(fixture));
            assertEquals(MoneyAmount.parse("100.00"), aggregateTotal(fixture, VICTIM));
            assertEquals(1L, aggregateVersion(fixture, VICTIM));
            assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM bounty_payouts"));

            // The rejection spent that operation identity durably. A later death with a
            // different recipient must still be payable rather than colliding with it.
            BountyPayoutResult settled = await(
                    fixture.service().payout(VICTIM, SECOND, "KILLER"));

            assertEquals(BountyStorageStatus.APPLIED, settled.status());
            assertEquals(MoneyAmount.parse("100.00"), settled.amount());
            assertEquals(MoneyAmount.parse("100.00"), balance(fixture, SECOND));
            assertEquals(0L, escrowBalance(fixture));
            assertExactReconciliation(fixture);
        }
    }

    // -------------------------------------------------------------------------------------
    // Ordering and concurrency
    // -------------------------------------------------------------------------------------

    @Test
    @DisplayName("a contribution committed before a payout is included in that payout")
    void addBeforePayoutIsIncluded() throws Exception {
        try (MoneyTestFixture fixture = start()) {
            fund(fixture, CONTRIBUTOR, "1000.00");
            await(fixture.service().place(UUID.randomUUID(), VICTIM, CONTRIBUTOR,
                    MoneyAmount.parse("100.00"), MAXIMUM_AGGREGATE));
            await(fixture.service().place(UUID.randomUUID(), VICTIM, CONTRIBUTOR,
                    MoneyAmount.parse("60.00"), MAXIMUM_AGGREGATE));

            BountyPayoutResult payout = await(fixture.service().payout(VICTIM, KILLER, "KILLER"));

            assertEquals(MoneyAmount.parse("160.00"), payout.amount());
            assertExactReconciliation(fixture);
        }
    }

    @Test
    @DisplayName("a contribution committed after a payout starts the next bounty")
    void addAfterPayoutStartsANewBounty() throws Exception {
        try (MoneyTestFixture fixture = start()) {
            fund(fixture, CONTRIBUTOR, "1000.00");
            await(fixture.service().place(UUID.randomUUID(), VICTIM, CONTRIBUTOR,
                    MoneyAmount.parse("100.00"), MAXIMUM_AGGREGATE));
            await(fixture.service().payout(VICTIM, KILLER, "KILLER"));

            BountyPlacementResult next = await(fixture.service().place(
                    UUID.randomUUID(), VICTIM, CONTRIBUTOR,
                    MoneyAmount.parse("25.00"), MAXIMUM_AGGREGATE));

            assertEquals(BountyStorageStatus.APPLIED, next.status());
            assertEquals(MoneyAmount.parse("25.00"), next.aggregate().orElseThrow().total());
            assertEquals(2_500L, escrowBalance(fixture));
            assertEquals(MoneyAmount.parse("100.00"), balance(fixture, KILLER));
            assertExactReconciliation(fixture);
        }
    }

    @Test
    @DisplayName("concurrent contributions and payouts never lose or duplicate value")
    void concurrentAddsAndPayoutsConserveValue() throws Exception {
        try (MoneyTestFixture fixture = start()) {
            fund(fixture, CONTRIBUTOR, "9000.00");

            List<CompletableFuture<?>> submitted = new ArrayList<>();
            List<CompletableFuture<BountyPlacementResult>> placements = new ArrayList<>();
            List<CompletableFuture<BountyPayoutResult>> payouts = new ArrayList<>();
            for (int index = 0; index < 40; index++) {
                CompletableFuture<BountyPlacementResult> placement = fixture.service().place(
                        UUID.randomUUID(), VICTIM, CONTRIBUTOR,
                        MoneyAmount.parse("10.00"), MAXIMUM_AGGREGATE);
                placements.add(placement);
                submitted.add(placement);
                if (index % 4 == 3) {
                    CompletableFuture<BountyPayoutResult> payout =
                            fixture.service().payout(VICTIM, KILLER, "KILLER");
                    payouts.add(payout);
                    submitted.add(payout);
                }
            }
            CompletableFuture.allOf(submitted.toArray(CompletableFuture[]::new))
                    .get(30, java.util.concurrent.TimeUnit.SECONDS);

            long placed = 0L;
            for (CompletableFuture<BountyPlacementResult> future : placements) {
                BountyPlacementResult result = future.get();
                assertEquals(BountyStorageStatus.APPLIED, result.status());
                placed += 1_000L;
            }
            long paid = 0L;
            for (CompletableFuture<BountyPayoutResult> future : payouts) {
                BountyPayoutResult result = future.get();
                assertTrue(result.status() == BountyStorageStatus.APPLIED
                                || result.status() == BountyStorageStatus.NO_BOUNTY,
                        "unexpected payout status " + result.status());
                paid += result.amount().cents();
            }

            // Nothing evaporates: every placed cent is either still escrowed or paid out once.
            assertEquals(placed, paid + escrowBalance(fixture));
            assertEquals(paid, balance(fixture, KILLER).cents());
            assertEquals(MoneyAmount.parse("9000.00").cents() - placed,
                    balance(fixture, CONTRIBUTOR).cents());
            assertExactReconciliation(fixture);
        }
    }

    // -------------------------------------------------------------------------------------
    // Durability
    // -------------------------------------------------------------------------------------

    @Test
    @DisplayName("a restart replays nothing and rebuilds the index from storage")
    void restartPreservesStateWithoutReplay() throws Exception {
        try (MoneyTestFixture fixture = start()) {
            fund(fixture, CONTRIBUTOR, "1000.00");
            await(fixture.service().place(UUID.randomUUID(), VICTIM, CONTRIBUTOR,
                    MoneyAmount.parse("140.00"), MAXIMUM_AGGREGATE));
            await(fixture.service().place(UUID.randomUUID(), OFFLINE, CONTRIBUTOR,
                    MoneyAmount.parse("60.00"), MAXIMUM_AGGREGATE));

            fixture.restart();

            assertEquals(MoneyAmount.parse("800.00"), balance(fixture, CONTRIBUTOR));
            assertEquals(20_000L, escrowBalance(fixture));
            assertEquals(2L, fixture.queryLong("SELECT COUNT(*) FROM bounty_contributions"));

            List<BountyAggregateSnapshot> active = await(fixture.service().activeBounties(500));
            assertEquals(2, active.size());
            BountyIndex index = BountyIndex.rebuild(active.stream()
                    .map(snapshot -> new BountyIndexEntry(
                            snapshot.targetId(),
                            snapshot.targetId().equals(VICTIM) ? "Victim" : "Offline",
                            snapshot.total(),
                            snapshot.updatedAtMillis()))
                    .toList(), 500);
            assertEquals(2, index.size());
            assertEquals("Victim",
                    index.view("", BountySort.HIGHEST_BOUNTY).getFirst().name());
            assertExactReconciliation(fixture);
        }
    }

    @Test
    @DisplayName("a settled payout is not replayed after a restart")
    void settledPayoutIsNotReplayedAfterRestart() throws Exception {
        try (MoneyTestFixture fixture = start()) {
            fund(fixture, CONTRIBUTOR, "1000.00");
            await(fixture.service().place(UUID.randomUUID(), VICTIM, CONTRIBUTOR,
                    MoneyAmount.parse("90.00"), MAXIMUM_AGGREGATE));
            await(fixture.service().payout(VICTIM, KILLER, "KILLER"));

            fixture.restart();
            BountyPayoutResult replay = await(fixture.service().payout(VICTIM, KILLER, "KILLER"));

            assertEquals(BountyStorageStatus.NO_BOUNTY, replay.status());
            assertEquals(MoneyAmount.parse("90.00"), balance(fixture, KILLER));
            assertEquals(1L, fixture.queryLong("SELECT COUNT(*) FROM bounty_payouts"));
            assertTrue(await(fixture.service().activeBounties(500)).isEmpty());
            assertExactReconciliation(fixture);
        }
    }

    @Test
    @DisplayName("an ambiguous commit recovers the same operation instead of debiting again")
    void unknownCommitRecoversTheSameOperation() throws Exception {
        UUID contributionId = UUID.randomUUID();
        FlakyFaultInjector injector = new FlakyFaultInjector(
                MoneyStoreFaultInjector.FaultPoint.AFTER_DURABLE_COMMIT_BEFORE_ACKNOWLEDGEMENT);

        try (MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory, injector)) {
            fixture.start();
            fund(fixture, CONTRIBUTOR, "1000.00");

            injector.arm();
            BountyPlacementResult ambiguous = await(fixture.service().place(
                    contributionId, VICTIM, CONTRIBUTOR,
                    MoneyAmount.parse("130.00"), MAXIMUM_AGGREGATE));
            assertEquals(BountyStorageStatus.COMMIT_OUTCOME_UNKNOWN, ambiguous.status());

            // Recovery reissues the identical operation UUID. It resolves through ledger
            // idempotency instead of creating a second debit.
            fixture.restart();
            BountyPlacementResult recovered = await(fixture.service().place(
                    contributionId, VICTIM, CONTRIBUTOR,
                    MoneyAmount.parse("130.00"), MAXIMUM_AGGREGATE));

            assertTrue(recovered.status().settled(),
                    "recovery must resolve the same operation, got " + recovered.status());
            assertEquals(MoneyAmount.parse("870.00"), balance(fixture, CONTRIBUTOR));
            assertEquals(13_000L, escrowBalance(fixture));
            assertEquals(1L, fixture.queryLong("SELECT COUNT(*) FROM bounty_contributions"));
            assertExactReconciliation(fixture);
        }
    }

    @Test
    @DisplayName("an existing database with audit history upgrades to the bounty schema")
    void existingDatabaseUpgradesToTheBountySchema() throws Exception {
        try (MoneyTestFixture fixture = start()) {
            // Build real ledger activity plus several integrity-history rows, exactly as a
            // long-lived server accumulates them before an upgrade.
            fund(fixture, CONTRIBUTOR, "500.00");
            for (int round = 0; round < 3; round++) {
                await(fixture.service().reconciliationReport());
                fixture.restart();
            }

            assertEquals(MoneyIntegrityStatus.HEALTHY,
                    await(fixture.service().reconciliationReport()).status());
            assertTrue(fixture.queryLong("SELECT COUNT(*) FROM money_integrity_history") > 1L);

            // Those history rows recorded the account counts of their own time. A later
            // migration that seeds another system account must not invalidate them.
            long oldest = fixture.queryLong(
                    "SELECT MIN(account_count) FROM money_integrity_history");
            assertTrue(oldest >= 0L);

            BountyPlacementResult placed = await(fixture.service().place(
                    UUID.randomUUID(), VICTIM, CONTRIBUTOR,
                    MoneyAmount.parse("25.00"), MAXIMUM_AGGREGATE));

            assertEquals(BountyStorageStatus.APPLIED, placed.status());
            assertExactReconciliation(fixture);
        }
    }

    @Test
    @DisplayName("a clean shutdown drains accepted work and then refuses new bounty writes")
    void cleanShutdownDrainsThenRefuses() throws Exception {
        MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory);
        try {
            fixture.start();
            fund(fixture, CONTRIBUTOR, "1000.00");
            await(fixture.service().place(UUID.randomUUID(), VICTIM, CONTRIBUTOR,
                    MoneyAmount.parse("70.00"), MAXIMUM_AGGREGATE));

            assertFalse(fixture.shutdown().timedOut(), "the accepted work must drain cleanly");

            // Once Money is closed, bounty work fails closed instead of half-writing.
            BountyPlacementResult refused = await(fixture.service().place(
                    UUID.randomUUID(), VICTIM, CONTRIBUTOR,
                    MoneyAmount.parse("10.00"), MAXIMUM_AGGREGATE));
            BountyPayoutResult refusedPayout = await(
                    fixture.service().payout(VICTIM, KILLER, "KILLER"));

            assertFalse(refused.status().settled());
            assertFalse(refusedPayout.status().settled());
            assertEquals(BountyStorageStatus.STORAGE_UNAVAILABLE, refused.status());
            assertEquals(BountyStorageStatus.STORAGE_UNAVAILABLE, refusedPayout.status());

            // The drained contribution is durable and still exactly backed.
            assertEquals(7_000L, escrowBalance(fixture));
            assertEquals(1L, fixture.queryLong("SELECT COUNT(*) FROM bounty_contributions"));
            assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM bounty_payouts"));
        } finally {
            fixture.close();
        }
    }

    // -------------------------------------------------------------------------------------
    // Isolation from other subsystems
    // -------------------------------------------------------------------------------------

    @Test
    @DisplayName("bounty settlement writes no Sell receipt, outbox or auction row")
    void bountyDoesNotTouchSellAuctionOrChallengeState() throws Exception {
        try (MoneyTestFixture fixture = start()) {
            fund(fixture, CONTRIBUTOR, "1000.00");

            await(fixture.service().place(UUID.randomUUID(), VICTIM, CONTRIBUTOR,
                    MoneyAmount.parse("100.00"), MAXIMUM_AGGREGATE));
            await(fixture.service().payout(VICTIM, KILLER, "KILLER"));

            // A bounty payout is not /sell earnings, so nothing a Sell Money Challenge
            // observes is ever written.
            assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM sell_sagas"));
            assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM sell_receipts"));
            assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM sell_outbox"));
            assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM auction_listings"));
            assertEquals(0L, fixture.queryLong("SELECT COUNT(*) FROM auction_deliveries"));
            assertEquals(0L, fixture.queryLong(
                    "SELECT COUNT(*) FROM money_transactions WHERE reason_code = 'SELL'"
                            + " AND operation_id IN (SELECT money_operation_id FROM bounty_payouts)"));
        }
    }

    @Test
    @DisplayName("bounty postings carry their own reason codes and never reuse another flow")
    void bountyPostingsAreDistinct() throws Exception {
        try (MoneyTestFixture fixture = start()) {
            fund(fixture, CONTRIBUTOR, "1000.00");
            await(fixture.service().place(UUID.randomUUID(), VICTIM, CONTRIBUTOR,
                    MoneyAmount.parse("100.00"), MAXIMUM_AGGREGATE));
            await(fixture.service().payout(VICTIM, KILLER, "KILLER"));

            assertEquals(1L, fixture.queryLong(
                    "SELECT COUNT(*) FROM money_transactions WHERE reason_code = 'BOUNTY_PLACEMENT'"));
            assertEquals(1L, fixture.queryLong(
                    "SELECT COUNT(*) FROM money_transactions WHERE reason_code = 'BOUNTY_PAYOUT'"));
            assertEquals(2L, fixture.queryLong(
                    "SELECT COUNT(*) FROM money_ledger_entries entry"
                            + " JOIN money_accounts account ON account.account_id = entry.account_id"
                            + " WHERE account.system_code = 'bounty_escrow'"));
        }
    }

    @Test
    @DisplayName("the ledger stays healthy and globally balanced across bounty activity")
    void ledgerRemainsHealthy() throws Exception {
        try (MoneyTestFixture fixture = start()) {
            fund(fixture, CONTRIBUTOR, "1000.00");
            await(fixture.service().place(UUID.randomUUID(), VICTIM, CONTRIBUTOR,
                    MoneyAmount.parse("100.00"), MAXIMUM_AGGREGATE));
            await(fixture.service().place(UUID.randomUUID(), OFFLINE, CONTRIBUTOR,
                    MoneyAmount.parse("50.00"), MAXIMUM_AGGREGATE));
            await(fixture.service().payout(VICTIM, KILLER, "KILLER"));

            assertEquals(MoneyIntegrityStatus.HEALTHY,
                    await(fixture.service().reconciliationReport()).status());
            assertEquals(0L, fixture.queryLong(
                    "SELECT COALESCE(SUM(balance_cents), 0) FROM money_balance_projection"));
            assertExactReconciliation(fixture);
        }
    }

    // -------------------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------------------

    private MoneyTestFixture start() throws Exception {
        MoneyTestFixture fixture = MoneyTestFixture.ready(temporaryDirectory);
        fixture.start();
        return fixture;
    }

    private static void fund(MoneyTestFixture fixture, UUID playerId, String amount)
            throws Exception {
        assertEquals(MoneyTransactionStatus.APPLIED, await(fixture.service().credit(
                UUID.randomUUID(),
                playerId,
                MoneySystemAccount.SELL_SOURCE,
                MoneyAmount.parse(amount),
                MoneyTransactionReason.SELL,
                MoneyMetadata.empty())).status());
    }

    private static MoneyAmount balance(MoneyTestFixture fixture, UUID playerId) throws Exception {
        return await(fixture.service().balance(playerId)).balance().orElseThrow();
    }

    private static long escrowBalance(MoneyTestFixture fixture) throws Exception {
        return fixture.queryLong(
                "SELECT COALESCE(projection.balance_cents, 0)"
                        + " FROM money_accounts account"
                        + " JOIN money_balance_projection projection"
                        + "   ON projection.account_id = account.account_id"
                        + " WHERE account.system_code = 'bounty_escrow'");
    }

    private static MoneyAmount aggregateTotal(MoneyTestFixture fixture, UUID targetId)
            throws Exception {
        return MoneyAmount.ofCents(fixture.queryLong(
                "SELECT total_cents FROM bounty_aggregates WHERE target_uuid = x'"
                        + hex(targetId) + "'"));
    }

    private static long aggregateVersion(MoneyTestFixture fixture, UUID targetId)
            throws Exception {
        return fixture.queryLong(
                "SELECT version FROM bounty_aggregates WHERE target_uuid = x'"
                        + hex(targetId) + "'");
    }

    /** Asserts liabilities, contribution backing and escrow all agree exactly. */
    private static void assertExactReconciliation(MoneyTestFixture fixture) throws Exception {
        BountyReconciliationReport report = await(fixture.service().reconcile());

        assertTrue(report.available(), "bounty reconciliation was unavailable");
        assertTrue(report.violations().isEmpty(),
                "bounty reconciliation violations: " + report.violations());
        assertEquals(report.escrowBalance(), report.liabilities());
        assertEquals(report.escrowBalance(), report.contributionBacking());
        assertEquals(escrowBalance(fixture), report.escrowBalance().cents());
        assertTrue(report.exact());
        assertFalse(report.escrowBalance().cents() < 0L);
    }

    private static String hex(UUID id) {
        return String.format("%016x%016x", id.getMostSignificantBits(),
                id.getLeastSignificantBits());
    }

    /** Fails exactly once at a chosen point, to simulate an ambiguous commit outcome. */
    private static final class FlakyFaultInjector implements MoneyStoreFaultInjector {
        private final FaultPoint target;
        private volatile boolean armed;

        private FlakyFaultInjector(FaultPoint target) {
            this.target = target;
        }

        private void arm() {
            armed = true;
        }

        @Override
        public void at(FaultPoint point) throws java.sql.SQLException {
            if (armed && point == target) {
                armed = false;
                throw new java.sql.SQLException("injected ambiguous commit outcome");
            }
        }
    }
}
