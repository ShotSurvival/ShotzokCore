package com.shotzok.adminpanel.auth;

import java.io.IOException;

public final class AdminAuthMigrationException extends IOException {
    public enum Code {
        PRIVATE_PATH_REJECTED,
        LEGACY_SOURCE_REJECTED,
        PRIVATE_DESTINATION_REJECTED,
        AUTHORITATIVE_STATE_CONFLICT,
        DESTINATION_WRITE_FAILED
    }

    private final Code code;

    AdminAuthMigrationException(Code code) {
        super("Admin authentication migration failed: " + code.name() + ".");
        this.code = code;
    }

    public Code code() {
        return code;
    }
}
