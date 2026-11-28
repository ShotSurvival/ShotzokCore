package com.shotzok.economy.operations;

import java.util.Map;
import java.util.Objects;

record EconomyOperationsConfig(
        boolean enabled,
        String moneyInspectPermission,
        String moneyAdjustPermission,
        String moneyReconcilePermission,
        String auctionInspectPermission,
        String auctionCancelPermission,
        String auctionIntegrityPermission,
        int confirmationSeconds,
        int maximumPendingConfirmations,
        int historyPageSize,
        int maximumReasonLength,
        int readCooldownMillis,
        Map<String, String> messages
) {
    EconomyOperationsConfig {
        moneyInspectPermission = permission(moneyInspectPermission);
        moneyAdjustPermission = permission(moneyAdjustPermission);
        moneyReconcilePermission = permission(moneyReconcilePermission);
        auctionInspectPermission = permission(auctionInspectPermission);
        auctionCancelPermission = permission(auctionCancelPermission);
        auctionIntegrityPermission = permission(auctionIntegrityPermission);
        messages = Map.copyOf(messages);
        if (confirmationSeconds < 5 || confirmationSeconds > 300
                || maximumPendingConfirmations < 1 || maximumPendingConfirmations > 1024
                || historyPageSize < 1 || historyPageSize > 25
                || maximumReasonLength < 8 || maximumReasonLength > 160
                || readCooldownMillis < 0 || readCooldownMillis > 60_000) {
            throw new IllegalArgumentException("Invalid bounded economy operations configuration.");
        }
    }

    String message(String key) {
        String value = messages.get(key);
        if (value == null) {
            throw new IllegalStateException("Missing operations message: " + key);
        }
        return value;
    }

    private static String permission(String value) {
        Objects.requireNonNull(value, "permission");
        if (!value.matches("[a-z0-9._-]{3,96}")) {
            throw new IllegalArgumentException("Invalid economy operations permission.");
        }
        return value;
    }
}
