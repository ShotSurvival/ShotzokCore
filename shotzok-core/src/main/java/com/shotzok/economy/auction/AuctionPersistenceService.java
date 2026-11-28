package com.shotzok.economy.auction;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public interface AuctionPersistenceService {
    CompletableFuture<AuctionStorageResult> prepare(
            AuctionPreparedListing listing,
            int maximumActiveListings);

    CompletableFuture<AuctionStorageResult> activate(UUID listingId, byte[] escrowProofSha256);

    CompletableFuture<AuctionStorageResult> abortPreparation(
            UUID listingId,
            UUID sellerId,
            byte[] retainedItemProofSha256);

    CompletableFuture<AuctionStorageResult> purchase(AuctionPurchaseRequest request);

    CompletableFuture<AuctionStorageResult> cancel(UUID listingId, int expectedRevision, UUID sellerId);

    CompletableFuture<List<AuctionStorageResult>> expire(Instant cutoff, int limit);

    CompletableFuture<Optional<AuctionListingSnapshot>> listing(UUID listingId);

    CompletableFuture<List<AuctionListingSnapshot>> listingsById(List<UUID> listingIds);

    CompletableFuture<List<AuctionListingSnapshot>> activeListings(AuctionPageRequest request);

    CompletableFuture<List<AuctionListingSnapshot>> listings(
            UUID sellerId,
            AuctionListingState state,
            long afterSequence,
            int limit);

    CompletableFuture<List<AuctionDeliverySnapshot>> claims(UUID ownerId, int limit);

    /** Exact receipt reconciliation, including completed rows outside the pending-claims page. */
    CompletableFuture<Optional<AuctionDeliverySnapshot>> delivery(UUID deliveryId, UUID ownerId);

    CompletableFuture<List<AuctionSellerNotificationSnapshot>> notifications(
            UUID sellerId,
            int limit);

    CompletableFuture<AuctionStorageResult> acknowledgeNotification(
            UUID notificationId,
            UUID sellerId);

    CompletableFuture<AuctionStorageResult> leaseDelivery(UUID deliveryId, UUID ownerId, UUID leaseToken);

    CompletableFuture<AuctionStorageResult> completeDelivery(
            UUID deliveryId,
            UUID ownerId,
            UUID leaseToken,
            byte[] durabilityProofSha256);

    CompletableFuture<AuctionIntegrityReport> auctionIntegrityReport();
}
