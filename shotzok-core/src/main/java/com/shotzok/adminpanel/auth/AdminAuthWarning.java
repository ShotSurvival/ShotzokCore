package com.shotzok.adminpanel.auth;

/** Fixed, non-secret operator warning categories for admin authentication. */
public enum AdminAuthWarning {
    PERMISSIONS_UNSUPPORTED,
    PERMISSIONS_NOT_APPLIED,
    LEGACY_BACKUP_FAILED,
    LEGACY_CLEANUP_FAILED,
    LEGACY_CONFIG_REJECTED,
    LEGACY_MARKER_UPDATE_FAILED,
    RELOAD_REJECTED,
    PERSISTENCE_FAILED,
    ROLLBACK_FAILED
}
