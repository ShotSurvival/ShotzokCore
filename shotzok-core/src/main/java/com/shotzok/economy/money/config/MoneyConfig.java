package com.shotzok.economy.money.config;

import com.shotzok.economy.money.MoneyAmount;
import java.util.Objects;

public record MoneyConfig(
        boolean enabled,
        String displayName,
        String symbol,
        MoneyAmount startBalance,
        MoneyAmount maximumBalance,
        MoneyAmount maximumTransaction,
        int busyTimeoutMillis,
        boolean requireWal,
        int queueCapacity,
        int shutdownTimeoutMillis,
        MoneyIntegrityMode integrityMode,
        boolean backupBeforeDestructiveMigrations,
        boolean failIfBackupCannotBeVerified,
        int backupRetentionCount
) {
    public MoneyConfig {
        displayName = validateText(displayName, "display name", 32);
        symbol = validateText(symbol, "symbol", 8);
        Objects.requireNonNull(startBalance, "startBalance");
        Objects.requireNonNull(maximumBalance, "maximumBalance");
        Objects.requireNonNull(maximumTransaction, "maximumTransaction");
        Objects.requireNonNull(integrityMode, "integrityMode");

        if (!startBalance.isZero()) {
            throw new IllegalArgumentException("Money start balance is fixed at 0.00.");
        }
        if (!maximumBalance.isPositive()) {
            throw new IllegalArgumentException("Maximum Money balance must be positive.");
        }
        if (!maximumTransaction.isPositive() || maximumTransaction.compareTo(maximumBalance) > 0) {
            throw new IllegalArgumentException("Maximum Money transaction must be positive and no greater than the maximum balance.");
        }
        if (!requireWal) {
            throw new IllegalArgumentException(
                    "SQLite WAL mode is a mandatory Money security invariant.");
        }
        if (busyTimeoutMillis < 100 || busyTimeoutMillis > 60_000) {
            throw new IllegalArgumentException("Money database busy timeout must be between 100 and 60000 milliseconds.");
        }
        if (queueCapacity < 64 || queueCapacity > 100_000) {
            throw new IllegalArgumentException("Money executor queue capacity must be between 64 and 100000.");
        }
        if (shutdownTimeoutMillis < 1_000 || shutdownTimeoutMillis > 120_000) {
            throw new IllegalArgumentException("Money shutdown timeout must be between 1000 and 120000 milliseconds.");
        }
        if (shutdownTimeoutMillis < busyTimeoutMillis + 1_000) {
            throw new IllegalArgumentException(
                    "Money shutdown timeout must exceed the database busy timeout by at least 1000 milliseconds.");
        }
        if (!backupBeforeDestructiveMigrations || !failIfBackupCannotBeVerified) {
            throw new IllegalArgumentException("Secure Money migration backups cannot be disabled.");
        }
        if (backupRetentionCount < 1 || backupRetentionCount > 100) {
            throw new IllegalArgumentException("Money backup retention count must be between 1 and 100.");
        }
    }

    private static String validateText(String value, String description, int maximumLength) {
        Objects.requireNonNull(value, description);
        if (value.isBlank()
                || value.length() > maximumLength
                || value.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Money currency " + description + " is invalid.");
        }
        return value;
    }
}
