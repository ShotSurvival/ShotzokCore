package com.shotzok.economy.operations;

import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.MoneyTransactionResult;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public interface MoneyOperatorService {
    CompletableFuture<MoneyAccountSnapshot> account(UUID playerId);

    CompletableFuture<MoneyHistoryPage> moneyHistory(UUID playerId, int page, int pageSize);

    CompletableFuture<MoneyTransactionResult> adjust(MoneyAdminAdjustment adjustment);

    /**
     * Applies the adjustment and, when it applied, reports the balance actually stored
     * afterwards. ADD and REMOVE are not compare-and-set, so the preview's resulting balance
     * may never have existed; staff feedback must use this value instead.
     */
    default CompletableFuture<AdjustmentOutcome> adjustAndReadBalance(MoneyAdminAdjustment adjustment) {
        return adjust(adjustment).thenApply(result -> new AdjustmentOutcome(result, Optional.empty()));
    }

    MoneyOperatorHealth health();

    /** @param balanceAfter the stored balance right after the adjustment, when it could be read */
    record AdjustmentOutcome(MoneyTransactionResult result, Optional<MoneyAmount> balanceAfter) {
        public AdjustmentOutcome {
            Objects.requireNonNull(result, "result");
            balanceAfter = balanceAfter == null ? Optional.empty() : balanceAfter;
        }
    }
}
