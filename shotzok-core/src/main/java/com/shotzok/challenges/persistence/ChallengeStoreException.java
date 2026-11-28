package com.shotzok.challenges.persistence;

final class ChallengeStoreException extends Exception {
    private final boolean fatal;
    private final String failureCode;

    ChallengeStoreException(
            String message,
            Throwable cause,
            boolean fatal,
            String failureCode
    ) {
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
