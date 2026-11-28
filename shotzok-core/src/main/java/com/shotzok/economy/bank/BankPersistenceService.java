package com.shotzok.economy.bank;

import java.util.*;
import java.util.concurrent.CompletableFuture;

public interface BankPersistenceService {
    CompletableFuture<BankSnapshot> bankSnapshot(UUID player);
    CompletableFuture<Boolean> configureBankTax(int basisPoints);
    /** Configures the daily accrual rate and the collection period in whole UTC days. */
    default CompletableFuture<Boolean> configureBankTax(int dailyBasisPoints, int periodDays) {
        return periodDays == 1 ? configureBankTax(dailyBasisPoints)
                : CompletableFuture.failedFuture(new UnsupportedOperationException("Bank tax periods unavailable"));
    }
    CompletableFuture<Long> sweepBankTax(long afterAccount, int limit);
    CompletableFuture<CashResult> prepareCash(CashPlan plan);
    CompletableFuture<CashResult> completeCash(UUID operation, UUID player, byte[] proof);
    CompletableFuture<Optional<CashPlan>> pendingCash(UUID player);
    CompletableFuture<Optional<CashOperation>> cashOperation(UUID operation);
    CompletableFuture<Boolean> checkoutRecorded(UUID operation);
    CompletableFuture<Long> flagCash(CashToken token, String action, String evidence);
    CompletableFuture<Long> flagCashStack(List<CashToken> tokens, String action, String evidence);
    CompletableFuture<List<DupeCase>> cashCases(long beforeId, int limit);
    CompletableFuture<List<DupeCase>> cashCases(long beforeId, int limit, String filter);
    CompletableFuture<List<CashCaseEvent>> cashCaseHistory(long id, long beforeEvent);
    CompletableFuture<Boolean> reviewCash(long id, String actor, String action, String detail);
    default CompletableFuture<Boolean> reviewCash(long id, long expectedVersion, String actor, String action, String detail) {
        return CompletableFuture.failedFuture(new UnsupportedOperationException("Versioned cash review unavailable"));
    }
    CompletableFuture<List<DupeCase>> cashNotifications();
    CompletableFuture<Boolean> acknowledgeCashNotification(long id, long version);
    CompletableFuture<CashResult> resolveCash(long id, long expectedVersion, UUID operation,
            UUID recipient, String actor, String action, String reason);
}
