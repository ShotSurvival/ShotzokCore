package com.shotzok.economy.sell;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public interface SellPersistenceService extends CompletedSellReceiptService {
    CompletableFuture<SellStorageResult> prepareChest(SellPreparedSale sale, byte[] source);

    CompletableFuture<java.util.Map<UUID, byte[]>> pendingChestSales();

    CompletableFuture<SellStorageResult> releaseChest(UUID saleId);

    CompletableFuture<NativeSellSessionResult> openNativeSession(
            UUID sessionId,
            UUID playerId,
            byte[] baselineBytes,
            byte[] baselineSha256);

    CompletableFuture<SellStorageResult> prepareNative(
            SellPreparedSale sale,
            UUID sessionId,
            byte[] postInventoryBytes,
            byte[] postInventorySha256);

    CompletableFuture<NativeSellSessionResult> transitionNativeSession(
            UUID sessionId,
            NativeSellSessionState expected,
            NativeSellSessionState target,
            String failureCode);

    CompletableFuture<Optional<NativeSellSessionSnapshot>> activeNativeSession(UUID playerId);

    CompletableFuture<Optional<NativeSellSessionSnapshot>> nativeSessionForSale(UUID saleId);

    CompletableFuture<SellStorageResult> prepare(SellPreparedSale sale);

    CompletableFuture<SellStorageResult> transition(
            UUID saleId,
            SellSagaState expected,
            SellSagaState target,
            byte[] proofSha256,
            String failureCode);

    /**
     * Atomically applies the immutable SELL Money transaction, writes the
     * completed receipt/outbox event, and advances the escrowed saga.
     */
    CompletableFuture<SellStorageResult> settleEscrowed(UUID saleId);

    CompletableFuture<Optional<SellSagaSnapshot>> activeSale(UUID playerId);

    CompletableFuture<Optional<SellSagaSnapshot>> sale(UUID saleId);

    CompletableFuture<List<SellSagaSnapshot>> recoverableSales(int limit);
}
