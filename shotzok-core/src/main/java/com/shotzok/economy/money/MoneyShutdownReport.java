package com.shotzok.economy.money;

public record MoneyShutdownReport(
        MoneyServiceState finalState,
        long acceptedOperations,
        long completedOperations,
        long rejectedOperations,
        boolean timedOut,
        String failureCode
) {
}
