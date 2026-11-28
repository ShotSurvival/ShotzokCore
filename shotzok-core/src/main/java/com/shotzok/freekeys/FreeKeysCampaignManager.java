package com.shotzok.freekeys;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.logging.Logger;

final class FreeKeysCampaignManager {
    private final FreeKeysRepository repository;
    private final Logger logger;
    private final Map<UUID, FreeKeysCampaign> campaigns = new LinkedHashMap<>();
    private final Map<UUID, FreeKeysClaim> claims = new LinkedHashMap<>();
    private UUID currentCampaignId;

    FreeKeysCampaignManager(FreeKeysRepository repository, Logger logger) {
        this.repository = repository;
        this.logger = logger;
        FreeKeysSnapshot loaded = repository.load();
        loaded.campaigns().forEach(campaign -> campaigns.put(campaign.id(), campaign));
        loaded.claims().forEach(claim -> claims.put(claim.id(), claim));
        this.currentCampaignId = loaded.currentCampaignId();
    }

    synchronized CreateResult create(FreeKeysCampaign campaign, long nowMillis) {
        FreeKeysCampaign current = currentCampaign();
        if (current != null && current.status(nowMillis) != FreeKeysCampaign.Status.ENDED) {
            return CreateResult.CAMPAIGN_ALREADY_RUNNING;
        }
        boolean duplicateName = campaigns.values().stream()
                .anyMatch(existing -> existing.internalName().equalsIgnoreCase(campaign.internalName()));
        if (duplicateName) {
            return CreateResult.DUPLICATE_NAME;
        }
        UUID previousCurrent = currentCampaignId;
        campaigns.put(campaign.id(), campaign);
        currentCampaignId = campaign.id();
        if (!save()) {
            campaigns.remove(campaign.id());
            currentCampaignId = previousCurrent;
            return CreateResult.STORAGE_ERROR;
        }
        return CreateResult.CREATED;
    }

    synchronized boolean stopCurrent(long nowMillis) {
        FreeKeysCampaign campaign = currentCampaign();
        if (campaign == null || campaign.status(nowMillis) == FreeKeysCampaign.Status.ENDED) {
            return false;
        }
        FreeKeysCampaign stopped = campaign.stopped(nowMillis);
        campaigns.put(stopped.id(), stopped);
        if (!save()) {
            campaigns.put(campaign.id(), campaign);
            return false;
        }
        return true;
    }

    synchronized boolean extendCurrent(long extensionMillis, long nowMillis) {
        FreeKeysCampaign campaign = currentCampaign();
        if (campaign == null || campaign.status(nowMillis) == FreeKeysCampaign.Status.ENDED) {
            return false;
        }
        FreeKeysCampaign extended;
        try {
            extended = campaign.extended(extensionMillis);
        } catch (ArithmeticException | IllegalArgumentException exception) {
            return false;
        }
        campaigns.put(extended.id(), extended);
        if (!save()) {
            campaigns.put(campaign.id(), campaign);
            return false;
        }
        return true;
    }

    synchronized FreeKeysClaimResult claim(
            FreeKeysClaimContext context,
            long nowMillis,
            BooleanSupplier economyAvailable,
            BooleanSupplier rewardDeposit
    ) {
        FreeKeysCampaign campaign = activeCampaign(nowMillis);
        if (campaign == null) {
            return result(FreeKeysClaimResult.Status.NO_ACTIVE_CAMPAIGN, currentCampaign());
        }
        FreeKeysClaimResult.Status eligibility = eligibility(campaign, context, nowMillis);
        if (eligibility != null && !context.eligibilityBypass()) {
            return result(eligibility, campaign);
        }
        if (hasBlockingClaim(campaign, context)) {
            return result(FreeKeysClaimResult.Status.ALREADY_CLAIMED, campaign);
        }
        if (campaign.maximumClaims() > 0 && claimCount(campaign.id()) >= campaign.maximumClaims()) {
            FreeKeysCampaign stopped = campaign.stopped(nowMillis);
            campaigns.put(campaign.id(), stopped);
            if (!save()) {
                campaigns.put(campaign.id(), campaign);
            }
            return result(FreeKeysClaimResult.Status.MAXIMUM_CLAIMS_REACHED, campaign);
        }
        if (!economyAvailable.getAsBoolean()) {
            return result(FreeKeysClaimResult.Status.ECONOMY_UNAVAILABLE, campaign);
        }

        FreeKeysClaim pending = new FreeKeysClaim(
                UUID.randomUUID(),
                campaign.id(),
                context.playerId(),
                context.playerName(),
                null,
                Set.of(context.playerId()),
                context.firstPlayedMillis(),
                nowMillis,
                context.playtimeSeconds(),
                campaign.rewardKeys(),
                FreeKeysClaim.Status.PENDING);
        claims.put(pending.id(), pending);
        if (!save()) {
            claims.remove(pending.id());
            return result(FreeKeysClaimResult.Status.STORAGE_ERROR, campaign);
        }

        boolean deposited;
        try {
            deposited = rewardDeposit.getAsBoolean();
        } catch (RuntimeException exception) {
            logger.warning("Free Keys economy deposit threw "
                    + exception.getClass().getSimpleName() + ": " + exception.getMessage());
            deposited = false;
        }
        if (!deposited) {
            claims.remove(pending.id());
            if (!save()) {
                claims.put(pending.id(), pending);
                logger.severe("Could not roll back pending Free Keys claim " + pending.id()
                        + " after the economy rejected its payout. Manual review is required.");
            }
            return result(FreeKeysClaimResult.Status.ECONOMY_UNAVAILABLE, campaign);
        }

        FreeKeysClaim completed = pending.completed();
        FreeKeysCampaign previousCampaign = campaigns.get(campaign.id());
        claims.put(completed.id(), completed);
        if (campaign.maximumClaims() > 0
                && claimCount(campaign.id()) >= campaign.maximumClaims()) {
            campaigns.put(campaign.id(), campaign.stopped(nowMillis));
        }
        if (!save()) {
            claims.put(pending.id(), pending);
            campaigns.put(campaign.id(), previousCampaign);
            logger.severe("Keys were paid for Free Keys claim " + pending.id()
                    + ", but completion could not be saved. The durable pending reservation prevents a duplicate payout.");
        }
        return result(FreeKeysClaimResult.Status.SUCCESS, campaign);
    }

    synchronized FreeKeysCampaign currentCampaign() {
        return currentCampaignId == null ? null : campaigns.get(currentCampaignId);
    }

    synchronized FreeKeysCampaign activeCampaign(long nowMillis) {
        FreeKeysCampaign current = currentCampaign();
        return current != null && current.acceptsClaims(nowMillis) ? current : null;
    }

    synchronized List<FreeKeysCampaign> campaigns() {
        return campaigns.values().stream()
                .sorted(Comparator.comparingLong(FreeKeysCampaign::createdAtMillis).reversed())
                .toList();
    }

    synchronized FreeKeysCampaign campaign(UUID id) {
        return campaigns.get(id);
    }

    synchronized List<FreeKeysClaim> claims(UUID campaignId) {
        return claims.values().stream()
                .filter(claim -> claim.campaignId().equals(campaignId))
                .sorted(Comparator.comparingLong(FreeKeysClaim::claimedAtMillis).reversed())
                .toList();
    }

    synchronized int claimCount(UUID campaignId) {
        return (int) claims.values().stream()
                .filter(claim -> claim.campaignId().equals(campaignId))
                .count();
    }

    synchronized long completedRewardTotal(UUID campaignId) {
        return claims.values().stream()
                .filter(claim -> claim.campaignId().equals(campaignId))
                .filter(claim -> claim.status() == FreeKeysClaim.Status.COMPLETED)
                .mapToLong(FreeKeysClaim::rewardKeys)
                .sum();
    }

    synchronized int pendingCount(UUID campaignId) {
        return (int) claims.values().stream()
                .filter(claim -> claim.campaignId().equals(campaignId))
                .filter(claim -> claim.status() == FreeKeysClaim.Status.PENDING)
                .count();
    }

    private FreeKeysClaimResult.Status eligibility(
            FreeKeysCampaign campaign,
            FreeKeysClaimContext context,
            long nowMillis
    ) {
        return switch (campaign.eligibility()) {
            case ALL_PLAYERS -> null;
            case NEW_PLAYERS -> {
                if (context.firstPlayedMillis() <= 0L
                        || context.firstPlayedMillis() < campaign.startsAtMillis()) {
                    yield FreeKeysClaimResult.Status.NOT_NEW_PLAYER;
                }
                long windowSeconds = campaign.newPlayerWindowSeconds();
                long elapsedSeconds = Math.max(0L, nowMillis - context.firstPlayedMillis()) / 1_000L;
                if (windowSeconds > 0L && elapsedSeconds > windowSeconds) {
                    yield FreeKeysClaimResult.Status.NEW_PLAYER_WINDOW_EXPIRED;
                }
                yield null;
            }
            case MAX_PLAYTIME -> context.playtimeSeconds() >= campaign.maximumPlaytimeSeconds()
                    ? FreeKeysClaimResult.Status.TOO_MUCH_PLAYTIME
                    : null;
        };
    }

    private boolean hasBlockingClaim(FreeKeysCampaign current, FreeKeysClaimContext context) {
        for (FreeKeysClaim claim : claims.values()) {
            FreeKeysCampaign original = campaigns.get(claim.campaignId());
            boolean lifetime = current.claimFrequency() == FreeKeysClaimFrequency.LIFETIME
                    || original != null && original.claimFrequency() == FreeKeysClaimFrequency.LIFETIME;
            if (!lifetime && !claim.campaignId().equals(current.id())) {
                continue;
            }
            // Legacy group metadata is retained for audit, but only the actual claimant blocks itself.
            if (claim.playerId().equals(context.playerId())) {
                return true;
            }
        }
        return false;
    }

    private boolean save() {
        return repository.save(snapshot());
    }

    private FreeKeysSnapshot snapshot() {
        return new FreeKeysSnapshot(
                currentCampaignId,
                new ArrayList<>(campaigns.values()),
                new ArrayList<>(claims.values()));
    }

    private FreeKeysClaimResult result(
            FreeKeysClaimResult.Status status,
            FreeKeysCampaign campaign
    ) {
        return new FreeKeysClaimResult(status, campaign);
    }

    enum CreateResult {
        CREATED,
        CAMPAIGN_ALREADY_RUNNING,
        DUPLICATE_NAME,
        STORAGE_ERROR
    }
}
