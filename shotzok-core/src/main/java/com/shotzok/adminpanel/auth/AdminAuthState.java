package com.shotzok.adminpanel.auth;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

record AdminAuthState(
        int schemaVersion,
        MigrationState migration,
        AuthorizationMode authorizationMode,
        Set<UUID> authorizedUuids,
        Map<String, String> legacyAuthorizedNames,
        Set<UUID> pendingResetUuids,
        Map<String, String> pendingResetNames,
        Map<UUID, IdentityRecord> identities,
        Map<UUID, CredentialRecord> credentials
) {
    static final int CURRENT_SCHEMA_VERSION = 1;

    AdminAuthState {
        if (schemaVersion != CURRENT_SCHEMA_VERSION) {
            throw new IllegalArgumentException("Unsupported admin auth schema version.");
        }
        Objects.requireNonNull(migration, "migration");
        Objects.requireNonNull(authorizationMode, "authorizationMode");
        authorizedUuids = immutableSet(authorizedUuids);
        legacyAuthorizedNames = immutableNames(legacyAuthorizedNames.values());
        pendingResetUuids = immutableSet(pendingResetUuids);
        pendingResetNames = immutableNames(pendingResetNames.values());
        identities = immutableMap(identities);
        credentials = immutableMap(credentials);
    }

    static AdminAuthState empty() {
        return new AdminAuthState(
                CURRENT_SCHEMA_VERSION,
                MigrationState.complete(),
                AuthorizationMode.UUID_AND_LEGACY_NAMES,
                Set.of(),
                Map.of(),
                Set.of(),
                Map.of(),
                Map.of(),
                Map.of());
    }

    boolean isAuthorized(UUID uuid, String currentName) {
        Objects.requireNonNull(uuid, "uuid");
        if (authorizedUuids.contains(uuid)) {
            return true;
        }
        return authorizationMode == AuthorizationMode.UUID_AND_LEGACY_NAMES
                && legacyAuthorizedNames.containsKey(normalizeName(currentName));
    }

    boolean hasPendingReset(UUID uuid, String currentName) {
        Objects.requireNonNull(uuid, "uuid");
        if (pendingResetUuids.contains(uuid)
                || pendingResetNames.containsKey(normalizeName(currentName))) {
            return true;
        }
        IdentityRecord identity = identities.get(uuid);
        return identity != null
                && (pendingResetNames.containsKey(
                normalizeName(identity.currentName()))
                || identity.historicalNames().stream().anyMatch(name ->
                pendingResetNames.containsKey(normalizeName(name))));
    }

    AdminAuthState reconcileIdentity(UUID uuid, String currentName) {
        Objects.requireNonNull(uuid, "uuid");
        String checkedName = requireName(currentName);

        Set<UUID> nextAuthorizedUuids = new LinkedHashSet<>(authorizedUuids);
        Map<String, String> nextLegacyNames = new LinkedHashMap<>(legacyAuthorizedNames);
        String normalizedName = normalizeName(checkedName);
        if (authorizationMode == AuthorizationMode.UUID_AND_LEGACY_NAMES
                && nextLegacyNames.remove(normalizedName) != null) {
            nextAuthorizedUuids.add(uuid);
        }

        Map<UUID, IdentityRecord> nextIdentities = new LinkedHashMap<>(identities);
        IdentityRecord current = nextIdentities.get(uuid);
        if (current == null) {
            nextIdentities.put(uuid, new IdentityRecord(checkedName, List.of()));
        } else {
            nextIdentities.put(uuid, current.withCurrentName(checkedName));
        }

        return copy(
                migration,
                nextAuthorizedUuids,
                nextLegacyNames,
                pendingResetUuids,
                pendingResetNames,
                nextIdentities,
                credentials);
    }

    AdminAuthState withCredential(
            UUID uuid,
            CredentialRecord credential,
            String currentName
    ) {
        AdminAuthState reconciled = reconcileIdentity(uuid, currentName);
        Map<UUID, CredentialRecord> nextCredentials =
                new LinkedHashMap<>(reconciled.credentials);
        nextCredentials.put(uuid, Objects.requireNonNull(credential, "credential"));

        Set<UUID> nextResetUuids = new LinkedHashSet<>(
                reconciled.pendingResetUuids);
        nextResetUuids.remove(uuid);
        Map<String, String> nextResetNames = new LinkedHashMap<>(
                reconciled.pendingResetNames);
        nextResetNames.remove(normalizeName(currentName));

        IdentityRecord identity = reconciled.identities.get(uuid);
        if (identity != null) {
            for (String historicalName : identity.historicalNames()) {
                nextResetNames.remove(normalizeName(historicalName));
            }
        }

        return reconciled.copy(
                reconciled.migration,
                reconciled.authorizedUuids,
                reconciled.legacyAuthorizedNames,
                nextResetUuids,
                nextResetNames,
                reconciled.identities,
                nextCredentials);
    }

    AdminAuthState withMigration(MigrationState nextMigration) {
        return copy(
                nextMigration,
                authorizedUuids,
                legacyAuthorizedNames,
                pendingResetUuids,
                pendingResetNames,
                identities,
                credentials);
    }

    AdminAuthState withoutMigrationProgress() {
        return withMigration(MigrationState.complete());
    }

    boolean sameAuthorityAs(AdminAuthState other) {
        return other != null
                && withoutMigrationProgress().equals(
                other.withoutMigrationProgress());
    }

    @Override
    public String toString() {
        return "AdminAuthState[schemaVersion=" + schemaVersion
                + ", migration=" + migration.status()
                + ", authorizedUuidCount=" + authorizedUuids.size()
                + ", legacyNameCount=" + legacyAuthorizedNames.size()
                + ", resetCount="
                + (pendingResetUuids.size() + pendingResetNames.size())
                + ", identityCount=" + identities.size()
                + ", credentialCount=" + credentials.size() + "]";
    }

    private AdminAuthState copy(
            MigrationState nextMigration,
            Collection<UUID> nextAuthorizedUuids,
            Map<String, String> nextLegacyNames,
            Collection<UUID> nextResetUuids,
            Map<String, String> nextResetNames,
            Map<UUID, IdentityRecord> nextIdentities,
            Map<UUID, CredentialRecord> nextCredentials
    ) {
        return new AdminAuthState(
                schemaVersion,
                nextMigration,
                authorizationMode,
                new LinkedHashSet<>(nextAuthorizedUuids),
                nextLegacyNames,
                new LinkedHashSet<>(nextResetUuids),
                nextResetNames,
                nextIdentities,
                nextCredentials);
    }

    static Map<String, String> names(Collection<String> values) {
        return immutableNames(values);
    }

    static String normalizeName(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    static String requireName(String value) {
        String checked = value == null ? "" : value.trim();
        if (checked.isEmpty() || checked.length() > 64
                || checked.chars().anyMatch(character -> Character.isISOControl(character))) {
            throw new IllegalArgumentException("Staff display name is invalid.");
        }
        return checked;
    }

    private static <T> Set<T> immutableSet(Collection<T> values) {
        Objects.requireNonNull(values, "values");
        return Collections.unmodifiableSet(new LinkedHashSet<>(values));
    }

    private static <K, V> Map<K, V> immutableMap(Map<K, V> values) {
        Objects.requireNonNull(values, "values");
        return Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }

    private static Map<String, String> immutableNames(Collection<String> values) {
        Objects.requireNonNull(values, "values");
        Map<String, String> names = new LinkedHashMap<>();
        for (String value : values) {
            String checked = requireName(value);
            String normalized = normalizeName(checked);
            if (names.putIfAbsent(normalized, checked) != null) {
                throw new IllegalArgumentException(
                        "Duplicate case-insensitive staff name.");
            }
        }
        return Collections.unmodifiableMap(names);
    }

    enum AuthorizationMode {
        UUID_ONLY,
        UUID_AND_LEGACY_NAMES
    }

    record MigrationState(Status status, String legacyStateFingerprint) {
        MigrationState {
            Objects.requireNonNull(status, "status");
            legacyStateFingerprint = legacyStateFingerprint == null
                    ? ""
                    : legacyStateFingerprint;
            if (status == Status.CLEANUP_PENDING
                    && !legacyStateFingerprint.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException(
                        "Pending migration fingerprint is invalid.");
            }
            if (status == Status.COMPLETE && !legacyStateFingerprint.isEmpty()) {
                throw new IllegalArgumentException(
                        "Completed migration cannot retain a source fingerprint.");
            }
        }

        static MigrationState pending(String fingerprint) {
            return new MigrationState(Status.CLEANUP_PENDING, fingerprint);
        }

        static MigrationState complete() {
            return new MigrationState(Status.COMPLETE, "");
        }

        boolean cleanupPending() {
            return status == Status.CLEANUP_PENDING;
        }

        enum Status {
            CLEANUP_PENDING,
            COMPLETE
        }
    }

    record IdentityRecord(String currentName, List<String> historicalNames) {
        IdentityRecord {
            String checkedCurrentName = requireName(currentName);
            historicalNames = List.copyOf(immutableNames(historicalNames).values());
            if (historicalNames.stream().anyMatch(
                    name -> name.equalsIgnoreCase(checkedCurrentName))) {
                throw new IllegalArgumentException(
                        "Current staff name cannot also be historical.");
            }
            currentName = checkedCurrentName;
        }

        IdentityRecord withCurrentName(String nextName) {
            String checked = requireName(nextName);
            if (currentName.equals(checked)) {
                return this;
            }
            List<String> nextHistory = new ArrayList<>(historicalNames);
            if (!currentName.equalsIgnoreCase(checked)
                    && nextHistory.stream().noneMatch(
                    name -> name.equalsIgnoreCase(currentName))) {
                nextHistory.add(currentName);
            }
            nextHistory.removeIf(name -> name.equalsIgnoreCase(checked));
            return new IdentityRecord(checked, nextHistory);
        }

        @Override
        public String toString() {
            return "IdentityRecord[REDACTED]";
        }
    }

    record CredentialRecord(String salt, String keyHash, String createdAt) {
        CredentialRecord {
            Objects.requireNonNull(salt, "salt");
            Objects.requireNonNull(keyHash, "keyHash");
            createdAt = createdAt == null ? "" : createdAt;
            if (salt.isBlank() || salt.length() > 256) {
                throw new IllegalArgumentException("Credential salt is invalid.");
            }
            if (!keyHash.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("Credential hash is invalid.");
            }
        }

        @Override
        public String toString() {
            return "CredentialRecord[REDACTED]";
        }
    }
}
