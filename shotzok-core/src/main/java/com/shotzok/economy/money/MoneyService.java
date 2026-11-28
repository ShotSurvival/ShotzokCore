package com.shotzok.economy.money;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public interface MoneyService {
    CompletableFuture<MoneyBalanceResult> balance(UUID playerId);

    /**
     * One bounded authoritative query for positive, active player balances.
     * System accounts are excluded by storage authority.
     */
    CompletableFuture<MoneyLeaderboardResult> topPlayerBalances(int limit);

    CompletableFuture<MoneyTransactionResult> credit(
            UUID transactionId,
            UUID playerId,
            MoneySystemAccount source,
            MoneyAmount amount,
            MoneyTransactionReason reason,
            MoneyMetadata metadata);

    CompletableFuture<MoneyTransactionResult> debit(
            UUID transactionId,
            UUID playerId,
            MoneySystemAccount sink,
            MoneyAmount amount,
            MoneyTransactionReason reason,
            MoneyMetadata metadata);

    CompletableFuture<MoneyTransactionResult> transfer(
            UUID transactionId,
            UUID fromPlayerId,
            UUID toPlayerId,
            MoneyAmount amount,
            MoneyMetadata metadata);

    CompletableFuture<MoneyTransactionResult> applyBalanced(
            UUID transactionId,
            MoneyTransactionReason reason,
            List<LedgerPosting> postings,
            MoneyMetadata metadata);

    CompletableFuture<MoneyIntegrityReport> reconciliationReport();

    MoneyServiceState state();
}
