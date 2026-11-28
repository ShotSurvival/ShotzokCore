package com.shotzok.homes;

/** A player's homes could not be read or saved; the change was not made. */
public final class HomesStorageException extends RuntimeException {
    public HomesStorageException(String message) {
        super(message);
    }

    public HomesStorageException(String message, Throwable cause) {
        super(message, cause);
    }
}
