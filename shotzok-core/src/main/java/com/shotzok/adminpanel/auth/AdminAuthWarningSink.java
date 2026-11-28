package com.shotzok.adminpanel.auth;

@FunctionalInterface
public interface AdminAuthWarningSink {
    void warn(AdminAuthWarning warning);

    static AdminAuthWarningSink ignoring() {
        return warning -> {
        };
    }
}
