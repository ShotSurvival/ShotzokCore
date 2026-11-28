package com.shotzok.adminpanel.auth;

import java.util.Arrays;
import java.util.Objects;

/** Typed result for one serialized credential persistence operation. */
public final class CredentialPersistenceResult {
    public enum Status {
        UNCHANGED,
        IDENTITY_UPDATED,
        CREATED,
        RESET,
        NOT_AUTHORIZED,
        FAILED
    }

    public enum Failure {
        NONE,
        INVALID_IDENTITY,
        DISK_STATE_REJECTED,
        PERSISTENCE_FAILED
    }

    private final Status status;
    private final Failure failure;
    private char[] acknowledgedCredential;

    private CredentialPersistenceResult(
            Status status,
            Failure failure,
            char[] acknowledgedCredential
    ) {
        this.status = Objects.requireNonNull(status, "status");
        this.failure = Objects.requireNonNull(failure, "failure");
        this.acknowledgedCredential = acknowledgedCredential;
    }

    static CredentialPersistenceResult success(Status status) {
        return new CredentialPersistenceResult(status, Failure.NONE, null);
    }

    static CredentialPersistenceResult acknowledged(
            Status status,
            String credential
    ) {
        if (status != Status.CREATED && status != Status.RESET) {
            throw new IllegalArgumentException(
                    "Only credential creation or reset can be acknowledged.");
        }
        return new CredentialPersistenceResult(
                status,
                Failure.NONE,
                Objects.requireNonNull(credential, "credential").toCharArray());
    }

    static CredentialPersistenceResult failure(Failure failure) {
        if (failure == Failure.NONE) {
            throw new IllegalArgumentException("Failure reason is required.");
        }
        return new CredentialPersistenceResult(Status.FAILED, failure, null);
    }

    public Status status() {
        return status;
    }

    public Failure failure() {
        return failure;
    }

    public boolean succeeded() {
        return status != Status.FAILED && status != Status.NOT_AUTHORIZED;
    }

    public boolean invalidatesSession() {
        return status == Status.CREATED || status == Status.RESET;
    }

    /**
     * Returns a durably acknowledged generated credential at most once.
     * Failure results and unchanged records never expose one.
     */
    public synchronized String consumeAcknowledgedCredential() {
        if (acknowledgedCredential == null) {
            return null;
        }
        String credential = new String(acknowledgedCredential);
        Arrays.fill(acknowledgedCredential, '\0');
        acknowledgedCredential = null;
        return credential;
    }
}
