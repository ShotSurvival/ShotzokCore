package com.shotzok.economy.money.persistence;

final class MoneyStoreException extends Exception {
    private final boolean fatal;
    private final String failureCode;

    MoneyStoreException(String message, Throwable cause, boolean fatal) {
        this(message, cause, fatal, "STORAGE_FAILURE");
    }

    MoneyStoreException(String message, Throwable cause, boolean fatal, String failureCode) {
        super(message, cause);
        this.fatal = fatal;
        this.failureCode = failureCode;
    }

    boolean fatal() {
        return fatal;
    }

    String failureCode() {
        return failureCode;
    }
}
