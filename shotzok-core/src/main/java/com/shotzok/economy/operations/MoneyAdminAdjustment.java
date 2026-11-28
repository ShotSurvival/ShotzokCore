package com.shotzok.economy.operations;

import com.shotzok.economy.money.MoneyAmount;
import com.shotzok.economy.money.MoneyMetadata;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

public record MoneyAdminAdjustment(
        UUID operationId,
        UUID targetPlayerId,
        Operation operation,
        MoneyAmount requestedAmount,
        MoneyAmount ledgerDelta,
        Optional<MoneyAccountSnapshot> expectedSnapshot,
        MoneyMetadata metadata
) {
    public MoneyAdminAdjustment {
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(targetPlayerId, "targetPlayerId");
        Objects.requireNonNull(operation, "operation");
        Objects.requireNonNull(requestedAmount, "requestedAmount");
        Objects.requireNonNull(ledgerDelta, "ledgerDelta");
        expectedSnapshot = Objects.requireNonNull(expectedSnapshot, "expectedSnapshot");
        Objects.requireNonNull(metadata, "metadata");
        if (operation == Operation.SET && expectedSnapshot.isEmpty()) {
            throw new IllegalArgumentException("A set operation requires an authoritative snapshot.");
        }
        if (operation != Operation.SET && expectedSnapshot.isPresent()) {
            throw new IllegalArgumentException("Only set operations use compare-and-adjust.");
        }
        if (!requestedAmount.isPositive() && operation != Operation.SET) {
            throw new IllegalArgumentException("Add/remove amounts must be positive.");
        }
        if (operation != Operation.SET && !ledgerDelta.isPositive()) {
            throw new IllegalArgumentException("Add/remove ledger deltas must be positive.");
        }
        if (operation != Operation.SET && !requestedAmount.equals(ledgerDelta)) {
            throw new IllegalArgumentException("Add/remove payload amount does not match its ledger delta.");
        }
        if (operation == Operation.SET) {
            MoneyAccountSnapshot expected = expectedSnapshot.orElseThrow();
            if (!expected.playerId().equals(targetPlayerId)) {
                throw new IllegalArgumentException("Set expectation targets a different account.");
            }
            long expectedDelta;
            try {
                expectedDelta = Math.abs(Math.subtractExact(
                        requestedAmount.cents(), expected.balance().cents()));
            } catch (ArithmeticException exception) {
                throw new IllegalArgumentException("Set adjustment delta overflow.", exception);
            }
            if (ledgerDelta.cents() != expectedDelta) {
                throw new IllegalArgumentException("Set payload amount does not match its ledger delta.");
            }
        }
    }

    public enum Operation {
        ADD,
        REMOVE,
        SET
    }
}
