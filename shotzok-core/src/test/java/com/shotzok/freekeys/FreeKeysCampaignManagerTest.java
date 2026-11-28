package com.shotzok.freekeys;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

class FreeKeysCampaignManagerTest {
    private static final long NOW = 2_000_000_000_000L;

    @Test
    void allPlayersCampaignPaysExactlyOnce() {
        InMemoryRepository repository = new InMemoryRepository();
        FreeKeysCampaignManager manager = manager(repository);
        FreeKeysCampaign campaign = campaign(
                "all_players",
                FreeKeysEligibility.ALL_PLAYERS,
                FreeKeysClaimFrequency.LIFETIME,
                0,
                0L,
                3_600L);
        assertEquals(
                FreeKeysCampaignManager.CreateResult.CREATED,
                manager.create(campaign, NOW));
        AtomicInteger deposits = new AtomicInteger();

        FreeKeysClaimResult first = manager.claim(
                context(UUID.randomUUID(), NOW - 10_000L, 99_999L, false),
                NOW,
                () -> true,
                () -> {
                    deposits.incrementAndGet();
                    return true;
                });
        FreeKeysClaimResult duplicate = manager.claim(
                context(firstPlayer(manager), NOW - 10_000L, 0L, false),
                NOW + 1L,
                () -> true,
                () -> {
                    deposits.incrementAndGet();
                    return true;
                });

        assertEquals(FreeKeysClaimResult.Status.SUCCESS, first.status());
        assertEquals(FreeKeysClaimResult.Status.ALREADY_CLAIMED, duplicate.status());
        assertEquals(1, deposits.get());
        assertEquals(1, manager.claimCount(campaign.id()));
        assertEquals(500L, manager.completedRewardTotal(campaign.id()));
    }

    @Test
    void concurrentDoubleClickCreatesOneDurableClaimAndOneDeposit()
            throws Exception {
        FreeKeysCampaignManager manager = manager(new InMemoryRepository());
        FreeKeysCampaign campaign = campaign(
                "concurrent_claim",
                FreeKeysEligibility.ALL_PLAYERS,
                FreeKeysClaimFrequency.LIFETIME,
                0,
                0L,
                3_600L);
        assertEquals(FreeKeysCampaignManager.CreateResult.CREATED,
                manager.create(campaign, NOW));
        UUID player = UUID.randomUUID();
        FreeKeysClaimContext context = context(
                player, NOW - 10_000L, 0L, false);
        AtomicInteger deposits = new AtomicInteger();
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var first = executor.submit(() -> {
                ready.countDown();
                start.await();
                return manager.claim(context, NOW, () -> true, () -> {
                    deposits.incrementAndGet();
                    return true;
                }).status();
            });
            var second = executor.submit(() -> {
                ready.countDown();
                start.await();
                return manager.claim(context, NOW, () -> true, () -> {
                    deposits.incrementAndGet();
                    return true;
                }).status();
            });
            ready.await();
            start.countDown();
            assertEquals(
                    Set.of(
                            FreeKeysClaimResult.Status.SUCCESS,
                            FreeKeysClaimResult.Status.ALREADY_CLAIMED),
                    Set.of(first.get(), second.get()));
        } finally {
            executor.shutdownNow();
        }
        assertEquals(1, deposits.get());
        assertEquals(1, manager.claimCount(campaign.id()));
        assertEquals(500L, manager.completedRewardTotal(campaign.id()));
    }

    @Test
    void newPlayerModeChecksCampaignStartAndOptionalWindow() {
        FreeKeysCampaignManager manager = manager(new InMemoryRepository());
        FreeKeysCampaign campaign = campaign(
                "new_players",
                FreeKeysEligibility.NEW_PLAYERS,
                FreeKeysClaimFrequency.PER_CAMPAIGN,
                0,
                3L,
                3_600L);
        assertEquals(FreeKeysCampaignManager.CreateResult.CREATED, manager.create(campaign, NOW));

        FreeKeysClaimResult existing = manager.claim(
                context(UUID.randomUUID(), NOW - 2_000L, 0L, false),
                NOW,
                () -> true,
                () -> true);
        FreeKeysClaimResult expired = manager.claim(
                context(UUID.randomUUID(), NOW - 500L, 0L, false),
                NOW + 4_000L,
                () -> true,
                () -> true);
        FreeKeysClaimResult eligible = manager.claim(
                context(UUID.randomUUID(), NOW - 500L, 0L, false),
                NOW + 2_000L,
                () -> true,
                () -> true);

        assertEquals(FreeKeysClaimResult.Status.NOT_NEW_PLAYER, existing.status());
        assertEquals(FreeKeysClaimResult.Status.NEW_PLAYER_WINDOW_EXPIRED, expired.status());
        assertEquals(FreeKeysClaimResult.Status.SUCCESS, eligible.status());
    }

    @Test
    void disabledNewPlayerWindowUsesOnlyCampaignEnd() {
        FreeKeysCampaignManager manager = manager(new InMemoryRepository());
        FreeKeysCampaign campaign = campaign(
                "new_no_window",
                FreeKeysEligibility.NEW_PLAYERS,
                FreeKeysClaimFrequency.PER_CAMPAIGN,
                0,
                0L,
                3_600L);
        assertEquals(FreeKeysCampaignManager.CreateResult.CREATED, manager.create(campaign, NOW));

        FreeKeysClaimResult result = manager.claim(
                context(UUID.randomUUID(), NOW - 500L, 0L, false),
                NOW + 30_000L,
                () -> true,
                () -> true);

        assertEquals(FreeKeysClaimResult.Status.SUCCESS, result.status());
    }

    @Test
    void maximumPlaytimeIsStrictlyLessThanConfiguredLimit() {
        FreeKeysCampaignManager manager = manager(new InMemoryRepository());
        FreeKeysCampaign campaign = campaign(
                "playtime",
                FreeKeysEligibility.MAX_PLAYTIME,
                FreeKeysClaimFrequency.PER_CAMPAIGN,
                0,
                0L,
                3_600L);
        assertEquals(FreeKeysCampaignManager.CreateResult.CREATED, manager.create(campaign, NOW));

        FreeKeysClaimResult below = manager.claim(
                context(UUID.randomUUID(), NOW - 500L, 3_599L, false),
                NOW,
                () -> true,
                () -> true);
        FreeKeysClaimResult atLimit = manager.claim(
                context(UUID.randomUUID(), NOW - 500L, 3_600L, false),
                NOW,
                () -> true,
                () -> true);

        assertEquals(FreeKeysClaimResult.Status.SUCCESS, below.status());
        assertEquals(FreeKeysClaimResult.Status.TOO_MUCH_PLAYTIME, atLimit.status());
    }

    @Test
    void accountsClaimIndependently() {
        FreeKeysCampaignManager manager = manager(new InMemoryRepository());
        FreeKeysCampaign campaign = campaign(
                "alts",
                FreeKeysEligibility.ALL_PLAYERS,
                FreeKeysClaimFrequency.LIFETIME,
                0,
                0L,
                3_600L);
        assertEquals(FreeKeysCampaignManager.CreateResult.CREATED, manager.create(campaign, NOW));
        UUID master = UUID.randomUUID();
        UUID alt = UUID.randomUUID();

        assertEquals(
                FreeKeysClaimResult.Status.SUCCESS,
                manager.claim(
                        context(master, NOW - 500L, 0L, false),
                        NOW,
                        () -> true,
                        () -> true).status());
        AtomicInteger altDeposits = new AtomicInteger();
        FreeKeysClaimResult altResult = manager.claim(
                context(alt, NOW - 500L, 0L, false),
                NOW + 1L,
                () -> true,
                () -> {
                    altDeposits.incrementAndGet();
                    return true;
                });

        assertEquals(FreeKeysClaimResult.Status.SUCCESS, altResult.status());
        assertEquals(1, altDeposits.get());
    }

    @Test
    void perCampaignFrequencyAllowsAClaimInANewCampaign() {
        FreeKeysCampaignManager manager = manager(new InMemoryRepository());
        UUID player = UUID.randomUUID();
        FreeKeysCampaign first = campaign(
                "campaign_one",
                FreeKeysEligibility.ALL_PLAYERS,
                FreeKeysClaimFrequency.PER_CAMPAIGN,
                0,
                0L,
                3_600L);
        assertEquals(FreeKeysCampaignManager.CreateResult.CREATED, manager.create(first, NOW));
        assertEquals(
                FreeKeysClaimResult.Status.SUCCESS,
                manager.claim(
                        context(player, NOW, 0L, false),
                        NOW,
                        () -> true,
                        () -> true).status());
        assertTrue(manager.stopCurrent(NOW + 1L));

        FreeKeysCampaign second = campaign(
                "campaign_two",
                FreeKeysEligibility.ALL_PLAYERS,
                FreeKeysClaimFrequency.PER_CAMPAIGN,
                0,
                0L,
                3_600L);
        assertEquals(FreeKeysCampaignManager.CreateResult.CREATED, manager.create(second, NOW + 2L));
        assertEquals(
                FreeKeysClaimResult.Status.SUCCESS,
                manager.claim(
                        context(player, NOW, 0L, false),
                        NOW + 2L,
                        () -> true,
                        () -> true).status());
    }

    @Test
    void eligibilityBypassNeverBypassesDuplicateProtection() {
        FreeKeysCampaignManager manager = manager(new InMemoryRepository());
        FreeKeysCampaign campaign = campaign(
                "bypass",
                FreeKeysEligibility.MAX_PLAYTIME,
                FreeKeysClaimFrequency.LIFETIME,
                0,
                0L,
                60L);
        assertEquals(FreeKeysCampaignManager.CreateResult.CREATED, manager.create(campaign, NOW));
        UUID player = UUID.randomUUID();
        FreeKeysClaimContext bypassed =
                context(player, NOW, 999_999L, true);

        assertEquals(
                FreeKeysClaimResult.Status.SUCCESS,
                manager.claim(bypassed, NOW, () -> true, () -> true).status());
        assertEquals(
                FreeKeysClaimResult.Status.ALREADY_CLAIMED,
                manager.claim(bypassed, NOW + 1L, () -> true, () -> true).status());
    }

    @Test
    void reservationMustSaveBeforeEconomyDeposit() {
        InMemoryRepository repository = new InMemoryRepository();
        FreeKeysCampaignManager manager = manager(repository);
        FreeKeysCampaign campaign = campaign(
                "storage",
                FreeKeysEligibility.ALL_PLAYERS,
                FreeKeysClaimFrequency.LIFETIME,
                0,
                0L,
                3_600L);
        assertEquals(FreeKeysCampaignManager.CreateResult.CREATED, manager.create(campaign, NOW));
        repository.failNextSave = true;
        AtomicInteger deposits = new AtomicInteger();

        FreeKeysClaimResult result = manager.claim(
                context(UUID.randomUUID(), NOW, 0L, false),
                NOW,
                () -> true,
                () -> {
                    deposits.incrementAndGet();
                    return true;
                });

        assertEquals(FreeKeysClaimResult.Status.STORAGE_ERROR, result.status());
        assertEquals(0, deposits.get());
        assertEquals(0, manager.claimCount(campaign.id()));
    }

    @Test
    void failedEconomyDepositRollsBackReservationForSafeRetry() {
        FreeKeysCampaignManager manager = manager(new InMemoryRepository());
        FreeKeysCampaign campaign = campaign(
                "retry",
                FreeKeysEligibility.ALL_PLAYERS,
                FreeKeysClaimFrequency.LIFETIME,
                0,
                0L,
                3_600L);
        assertEquals(FreeKeysCampaignManager.CreateResult.CREATED, manager.create(campaign, NOW));
        UUID player = UUID.randomUUID();
        FreeKeysClaimContext context = context(player, NOW, 0L, false);

        assertEquals(
                FreeKeysClaimResult.Status.ECONOMY_UNAVAILABLE,
                manager.claim(context, NOW, () -> true, () -> false).status());
        assertEquals(0, manager.claimCount(campaign.id()));
        assertEquals(
                FreeKeysClaimResult.Status.SUCCESS,
                manager.claim(context, NOW + 1L, () -> true, () -> true).status());
    }

    @Test
    void reachingMaximumClaimsEndsCampaignImmediately() {
        FreeKeysCampaignManager manager = manager(new InMemoryRepository());
        FreeKeysCampaign campaign = campaign(
                "limited",
                FreeKeysEligibility.ALL_PLAYERS,
                FreeKeysClaimFrequency.PER_CAMPAIGN,
                1,
                0L,
                3_600L);
        assertEquals(FreeKeysCampaignManager.CreateResult.CREATED, manager.create(campaign, NOW));

        assertEquals(
                FreeKeysClaimResult.Status.SUCCESS,
                manager.claim(
                        context(UUID.randomUUID(), NOW, 0L, false),
                        NOW,
                        () -> true,
                        () -> true).status());

        assertEquals(FreeKeysCampaign.Status.ENDED, manager.currentCampaign().status(NOW));
        assertFalse(manager.currentCampaign().acceptsClaims(NOW));
    }

    @Test
    void completedClaimRemainsBlockedAfterManagerRestart() {
        InMemoryRepository repository = new InMemoryRepository();
        FreeKeysCampaignManager firstManager = manager(repository);
        FreeKeysCampaign campaign = campaign(
                "restart_complete",
                FreeKeysEligibility.ALL_PLAYERS,
                FreeKeysClaimFrequency.LIFETIME,
                0,
                0L,
                3_600L);
        assertEquals(
                FreeKeysCampaignManager.CreateResult.CREATED,
                firstManager.create(campaign, NOW));
        UUID player = UUID.randomUUID();
        FreeKeysClaimContext context =
                context(player, NOW, 0L, false);
        assertEquals(
                FreeKeysClaimResult.Status.SUCCESS,
                firstManager.claim(context, NOW, () -> true, () -> true).status());

        FreeKeysCampaignManager restarted = manager(repository);
        AtomicInteger deposits = new AtomicInteger();
        FreeKeysClaimResult duplicate = restarted.claim(
                context,
                NOW + 1L,
                () -> true,
                () -> {
                    deposits.incrementAndGet();
                    return true;
                });

        assertEquals(FreeKeysClaimResult.Status.ALREADY_CLAIMED, duplicate.status());
        assertEquals(0, deposits.get());
    }

    @Test
    void recoveredPendingReservationBlocksDuplicatePayout() {
        UUID campaignId = UUID.randomUUID();
        UUID player = UUID.randomUUID();
        FreeKeysCampaign campaign = new FreeKeysCampaign(
                campaignId,
                "restart_pending",
                "Admin",
                NOW - 10_000L,
                NOW - 1_000L,
                NOW + 86_400_000L,
                500L,
                "keys",
                FreeKeysEligibility.ALL_PLAYERS,
                0L,
                3_600L,
                0,
                FreeKeysClaimFrequency.LIFETIME,
                0L);
        FreeKeysClaim pending = new FreeKeysClaim(
                UUID.randomUUID(),
                campaignId,
                player,
                "Player",
                null,
                Set.of(player),
                NOW,
                NOW,
                0L,
                500L,
                FreeKeysClaim.Status.PENDING);
        InMemoryRepository repository = new InMemoryRepository();
        repository.snapshot = new FreeKeysSnapshot(
                campaignId,
                java.util.List.of(campaign),
                java.util.List.of(pending));
        FreeKeysCampaignManager restarted = manager(repository);
        AtomicInteger deposits = new AtomicInteger();

        FreeKeysClaimResult duplicate = restarted.claim(
                context(player, NOW, 0L, false),
                NOW + 1L,
                () -> true,
                () -> {
                    deposits.incrementAndGet();
                    return true;
                });

        assertEquals(FreeKeysClaimResult.Status.ALREADY_CLAIMED, duplicate.status());
        assertEquals(0, deposits.get());
        assertEquals(1, restarted.pendingCount(campaignId));
    }

    @Test
    void lifetimeClaimStillBlocksLaterPerCampaignPromotion() {
        FreeKeysCampaignManager manager = manager(new InMemoryRepository());
        UUID player = UUID.randomUUID();
        FreeKeysClaimContext context =
                context(player, NOW, 0L, false);
        FreeKeysCampaign lifetime = campaign(
                "lifetime_first",
                FreeKeysEligibility.ALL_PLAYERS,
                FreeKeysClaimFrequency.LIFETIME,
                0,
                0L,
                3_600L);
        assertEquals(
                FreeKeysCampaignManager.CreateResult.CREATED,
                manager.create(lifetime, NOW));
        assertEquals(
                FreeKeysClaimResult.Status.SUCCESS,
                manager.claim(context, NOW, () -> true, () -> true).status());
        assertTrue(manager.stopCurrent(NOW + 1L));

        FreeKeysCampaign later = campaign(
                "per_campaign_later",
                FreeKeysEligibility.ALL_PLAYERS,
                FreeKeysClaimFrequency.PER_CAMPAIGN,
                0,
                0L,
                3_600L);
        assertEquals(
                FreeKeysCampaignManager.CreateResult.CREATED,
                manager.create(later, NOW + 2L));
        assertEquals(
                FreeKeysClaimResult.Status.ALREADY_CLAIMED,
                manager.claim(context, NOW + 2L, () -> true, () -> true).status());
    }

    @Test
    void scheduledCampaignDoesNotAcceptClaimsBeforeItsStart() {
        InMemoryRepository repository = new InMemoryRepository();
        FreeKeysCampaign scheduled = new FreeKeysCampaign(
                UUID.randomUUID(),
                "scheduled",
                "Admin",
                NOW,
                NOW + 60_000L,
                NOW + 120_000L,
                500L,
                "keys",
                FreeKeysEligibility.ALL_PLAYERS,
                0L,
                3_600L,
                0,
                FreeKeysClaimFrequency.LIFETIME,
                0L);
        FreeKeysCampaignManager manager = manager(repository);
        assertEquals(FreeKeysCampaignManager.CreateResult.CREATED, manager.create(scheduled, NOW));

        assertEquals(
                FreeKeysClaimResult.Status.NO_ACTIVE_CAMPAIGN,
                manager.claim(
                        context(UUID.randomUUID(), NOW, 0L, false),
                        NOW,
                        () -> true,
                        () -> true).status());
        assertNotNull(manager.activeCampaign(NOW + 60_000L));
    }

    private FreeKeysCampaignManager manager(FreeKeysRepository repository) {
        return new FreeKeysCampaignManager(repository, Logger.getLogger("FreeKeysCampaignManagerTest"));
    }

    @Test
    void legacyGroupClaimsBlockOnlyTheirActualClaimantIncludingPendingPayments() {
        for (FreeKeysClaim.Status status : FreeKeysClaim.Status.values()) {
            UUID claimant = UUID.randomUUID();
            UUID formerAlt = UUID.randomUUID();
            UUID group = UUID.randomUUID();
            FreeKeysCampaign campaign = campaign("legacy", FreeKeysEligibility.ALL_PLAYERS,
                    FreeKeysClaimFrequency.LIFETIME, 0, 0L, 3600L);
            FreeKeysClaim claim = new FreeKeysClaim(UUID.randomUUID(), campaign.id(), claimant, "Claimant",
                    group, Set.of(claimant, formerAlt), NOW - 500L, NOW, 0L, 500L, status);
            InMemoryRepository repository = new InMemoryRepository();
            repository.snapshot = new FreeKeysSnapshot(campaign.id(), java.util.List.of(campaign), java.util.List.of(claim));
            FreeKeysCampaignManager restarted = manager(repository);
            AtomicInteger deposits = new AtomicInteger();
            assertEquals(FreeKeysClaimResult.Status.ALREADY_CLAIMED, restarted.claim(
                    new FreeKeysClaimContext(claimant, "Claimant", NOW - 500L, 0L, false), NOW,
                    () -> true, () -> { deposits.incrementAndGet(); return true; }).status());
            assertEquals(FreeKeysClaimResult.Status.SUCCESS, restarted.claim(
                    new FreeKeysClaimContext(formerAlt, "FormerAlt", NOW - 500L, 0L, false), NOW,
                    () -> true, () -> { deposits.incrementAndGet(); return true; }).status());
            assertEquals(1, deposits.get());
            assertTrue(repository.snapshot.claims().stream().anyMatch(old -> old.equals(claim)));
            assertEquals(FreeKeysClaimResult.Status.ALREADY_CLAIMED, manager(repository).claim(
                    new FreeKeysClaimContext(formerAlt, "FormerAlt", NOW - 500L, 0L, false), NOW,
                    () -> true, () -> { deposits.incrementAndGet(); return true; }).status());
            assertEquals(1, deposits.get());
        }
    }

    private FreeKeysCampaign campaign(
            String name,
            FreeKeysEligibility eligibility,
            FreeKeysClaimFrequency frequency,
            int maximumClaims,
            long newPlayerWindowSeconds,
            long maximumPlaytimeSeconds
    ) {
        return new FreeKeysCampaign(
                UUID.randomUUID(),
                name,
                "Admin",
                NOW - 10_000L,
                NOW - 1_000L,
                NOW + 86_400_000L,
                500L,
                "keys",
                eligibility,
                newPlayerWindowSeconds,
                maximumPlaytimeSeconds,
                maximumClaims,
                frequency,
                0L);
    }

    private FreeKeysClaimContext context(
            UUID player,
            long firstPlayed,
            long playtime,
            boolean bypass
    ) {
        return new FreeKeysClaimContext(
                player,
                "Player",
                firstPlayed,
                playtime,
                bypass);
    }

    private UUID firstPlayer(FreeKeysCampaignManager manager) {
        return manager.claims(manager.currentCampaign().id()).getFirst().playerId();
    }

    private static final class InMemoryRepository implements FreeKeysRepository {
        private FreeKeysSnapshot snapshot = FreeKeysSnapshot.empty();
        private boolean failNextSave;

        @Override
        public FreeKeysSnapshot load() {
            return snapshot;
        }

        @Override
        public boolean save(FreeKeysSnapshot snapshot) {
            if (failNextSave) {
                failNextSave = false;
                return false;
            }
            this.snapshot = snapshot;
            return true;
        }
    }
}
