package com.shotzok.economy.operations;

import com.shotzok.economy.auction.AuctionIntegrityReport;
import com.shotzok.economy.auction.AuctionStorageResult;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public interface AuctionOperatorService {
    CompletableFuture<Optional<AuctionOperatorModels.Inspection>> inspect(UUID listingId);

    CompletableFuture<AuctionOperatorModels.HistoryPage> auctionHistory(
            UUID playerId, int page, int pageSize);

    CompletableFuture<List<AuctionOperatorModels.Inspection>> holds(
            int page, int pageSize);

    CompletableFuture<AuctionStorageResult> cancel(AuctionOperatorModels.AdminCancel request);

    CompletableFuture<AuctionIntegrityReport> integrity();
}
