package com.shotzok.economy.money;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

public record MoneyTransactionRequest(
        UUID transactionId,
        MoneyOperationType operationType,
        MoneyTransactionReason reason,
        List<LedgerPosting> postings,
        MoneyMetadata metadata
) {
    public static final int MAXIMUM_POSTINGS = 64;

    public MoneyTransactionRequest {
        Objects.requireNonNull(transactionId, "transactionId");
        Objects.requireNonNull(operationType, "operationType");
        Objects.requireNonNull(reason, "reason");
        postings = List.copyOf(Objects.requireNonNull(postings, "postings"));
        metadata = Objects.requireNonNull(metadata, "metadata");
        if (postings.size() > MAXIMUM_POSTINGS) {
            throw new IllegalArgumentException("Money transaction contains too many postings.");
        }
    }
}
