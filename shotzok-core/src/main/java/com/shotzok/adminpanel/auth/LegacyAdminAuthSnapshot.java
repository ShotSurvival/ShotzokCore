package com.shotzok.adminpanel.auth;

import com.shotzok.core.StrictYamlConfigLoader;
import java.io.IOException;
import java.nio.file.Path;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

record LegacyAdminAuthSnapshot(
        StrictYamlConfigLoader.LoadedYaml loaded,
        AdminAuthState state,
        Set<String> presentLegacyPaths
) {
    static final List<String> LEGACY_PATHS = List.of(
            "security.allowed-staff-uuids",
            "security.allowed-staff",
            "security.reset-keys",
            "staff");

    LegacyAdminAuthSnapshot {
        loaded = java.util.Objects.requireNonNull(loaded, "loaded");
        state = java.util.Objects.requireNonNull(state, "state");
        presentLegacyPaths = Set.copyOf(presentLegacyPaths);
    }

    static LegacyAdminAuthSnapshot load(Path source) throws IOException {
        StrictYamlConfigLoader.LoadedYaml loaded =
                StrictYamlConfigLoader.load(source);
        YamlConfiguration yaml = loaded.yaml();
        Set<String> presentPaths = new LinkedHashSet<>();
        for (String path : LEGACY_PATHS) {
            if (yaml.contains(path)) {
                presentPaths.add(path);
            }
        }

        List<String> legacyUuidValues = optionalStringList(
                yaml,
                "security.allowed-staff-uuids",
                "legacy authorization UUID list");
        Set<UUID> authorizedUuids = uuidSet(
                legacyUuidValues,
                "legacy authorization UUID list");
        final Map<String, String> authorizedNames;
        try {
            authorizedNames = AdminAuthState.names(optionalStringList(
                    yaml,
                    "security.allowed-staff",
                    "legacy authorization name list"));
        } catch (IllegalArgumentException exception) {
            throw invalid("legacy authorization name list is invalid");
        }
        AdminAuthState.AuthorizationMode mode = authorizedUuids.isEmpty()
                ? AdminAuthState.AuthorizationMode.UUID_AND_LEGACY_NAMES
                : AdminAuthState.AuthorizationMode.UUID_ONLY;

        Set<UUID> resetUuids = new LinkedHashSet<>();
        List<String> resetNameValues = new ArrayList<>();
        for (String value : optionalStringList(
                yaml,
                "security.reset-keys",
                "legacy reset list")) {
            UUID parsed = canonicalUuidOrNull(value);
            if (parsed == null) {
                resetNameValues.add(value);
            } else {
                resetUuids.add(parsed);
            }
        }
        final Map<String, String> resetNames;
        try {
            resetNames = AdminAuthState.names(resetNameValues);
        } catch (IllegalArgumentException exception) {
            throw invalid("legacy reset name list is invalid");
        }

        Map<UUID, AdminAuthState.IdentityRecord> identities =
                new LinkedHashMap<>();
        Map<UUID, AdminAuthState.CredentialRecord> credentials =
                new LinkedHashMap<>();
        Set<UUID> seenStaff = new LinkedHashSet<>();
        if (yaml.contains("staff")) {
            ConfigurationSection staff = yaml.getConfigurationSection("staff");
            if (staff == null) {
                throw invalid("legacy staff data is not a mapping");
            }
            int index = 0;
            for (String key : staff.getKeys(false).stream().sorted().toList()) {
                index++;
                UUID uuid = parseUuid(key, "legacy staff record key");
                if (!seenStaff.add(uuid)) {
                    throw invalid("legacy staff records contain a duplicate UUID");
                }
                ConfigurationSection record = staff.getConfigurationSection(key);
                if (record == null) {
                    throw invalid("legacy staff record " + index
                            + " is not a mapping");
                }
                if (!Set.of("name", "salt", "key-hash", "created-at")
                        .containsAll(record.getKeys(false))) {
                    throw invalid("legacy staff record " + index
                            + " contains unsupported fields");
                }

                String name = optionalString(
                        record, "name", "legacy staff record " + index);
                if (!name.isEmpty()) {
                    try {
                        identities.put(uuid,
                                new AdminAuthState.IdentityRecord(
                                        name, List.of()));
                    } catch (IllegalArgumentException exception) {
                        throw invalid("legacy staff record " + index
                                + " has invalid identity metadata");
                    }
                }

                boolean hasSalt = record.contains("salt");
                boolean hasHash = record.contains("key-hash");
                if (hasSalt != hasHash) {
                    throw invalid("legacy staff record " + index
                            + " has an incomplete credential");
                }
                if (!hasSalt) {
                    continue;
                }
                String salt = requiredString(
                        record, "salt", "legacy staff record " + index);
                String hash = requiredString(
                        record, "key-hash", "legacy staff record " + index);
                String createdAt = optionalString(
                        record, "created-at", "legacy staff record " + index);
                validateCredential(salt, hash, createdAt, index);
                credentials.put(uuid, new AdminAuthState.CredentialRecord(
                        salt, hash, createdAt));
            }
        }

        validateUnambiguousNameBindings(
                identities,
                mode == AdminAuthState.AuthorizationMode.UUID_AND_LEGACY_NAMES
                        ? authorizedNames.keySet()
                        : Set.of(),
                resetNames.keySet());

        AdminAuthState state;
        try {
            state = new AdminAuthState(
                    AdminAuthState.CURRENT_SCHEMA_VERSION,
                    AdminAuthState.MigrationState.complete(),
                    mode,
                    authorizedUuids,
                    authorizedNames,
                    resetUuids,
                    resetNames,
                    identities,
                    credentials);
            if (mode == AdminAuthState.AuthorizationMode.UUID_AND_LEGACY_NAMES) {
                for (Map.Entry<UUID, AdminAuthState.IdentityRecord> entry
                        : identities.entrySet()) {
                    if (state.isAuthorized(
                            entry.getKey(), entry.getValue().currentName())) {
                        state = state.reconcileIdentity(
                                entry.getKey(), entry.getValue().currentName());
                    }
                }
            }
            state = bindResetNamesToKnownUuids(state);
        } catch (IllegalArgumentException exception) {
            throw invalid("legacy authentication records are inconsistent");
        }
        return new LegacyAdminAuthSnapshot(loaded, state, presentPaths);
    }

    boolean hasLegacyPaths() {
        return !presentLegacyPaths.isEmpty();
    }

    @Override
    public String toString() {
        return "LegacyAdminAuthSnapshot[REDACTED, legacyPathCount="
                + presentLegacyPaths.size() + "]";
    }

    private static AdminAuthState bindResetNamesToKnownUuids(
            AdminAuthState state
    ) {
        Set<UUID> uuids = new LinkedHashSet<>(state.pendingResetUuids());
        Map<String, String> names = new LinkedHashMap<>(state.pendingResetNames());
        for (Map.Entry<UUID, AdminAuthState.IdentityRecord> entry
                : state.identities().entrySet()) {
            String normalized = AdminAuthState.normalizeName(
                    entry.getValue().currentName());
            if (names.remove(normalized) != null) {
                uuids.add(entry.getKey());
            }
        }
        return new AdminAuthState(
                state.schemaVersion(),
                state.migration(),
                state.authorizationMode(),
                state.authorizedUuids(),
                state.legacyAuthorizedNames(),
                uuids,
                names,
                state.identities(),
                state.credentials());
    }

    private static void validateUnambiguousNameBindings(
            Map<UUID, AdminAuthState.IdentityRecord> identities,
            Set<String> activeAuthorizationNames,
            Set<String> resetNames
    ) throws IOException {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (AdminAuthState.IdentityRecord identity : identities.values()) {
            counts.merge(
                    AdminAuthState.normalizeName(identity.currentName()),
                    1,
                    Integer::sum);
        }
        for (Map.Entry<String, Integer> entry : counts.entrySet()) {
            if (entry.getValue() > 1
                    && (activeAuthorizationNames.contains(entry.getKey())
                    || resetNames.contains(entry.getKey()))) {
                throw invalid("legacy name-to-UUID binding is ambiguous");
            }
        }
    }

    private static List<String> optionalStringList(
            ConfigurationSection section,
            String path,
            String label
    ) throws IOException {
        if (!section.contains(path)) {
            return List.of();
        }
        Object raw = section.get(path);
        if (!(raw instanceof List<?> list)) {
            throw invalid(label + " must be a list");
        }
        List<String> values = new ArrayList<>(list.size());
        for (Object value : list) {
            if (!(value instanceof String string)) {
                throw invalid(label + " contains a non-string value");
            }
            values.add(string);
        }
        return values;
    }

    private static String optionalString(
            ConfigurationSection section,
            String path,
            String label
    ) throws IOException {
        if (!section.contains(path)) {
            return "";
        }
        return requiredString(section, path, label);
    }

    private static String requiredString(
            ConfigurationSection section,
            String path,
            String label
    ) throws IOException {
        Object raw = section.get(path);
        if (!(raw instanceof String string)) {
            throw invalid(label + " has a non-text field");
        }
        return string;
    }

    private static Set<UUID> uuidSet(List<String> values, String label)
            throws IOException {
        Set<UUID> uuids = new LinkedHashSet<>();
        for (String value : values) {
            UUID uuid = parseUuid(value, label);
            if (!uuids.add(uuid)) {
                throw invalid(label + " contains a duplicate");
            }
        }
        return uuids;
    }

    private static UUID parseUuid(String value, String label)
            throws IOException {
        try {
            if (value == null || !value.equals(value.trim())) {
                throw new IllegalArgumentException();
            }
            UUID uuid = UUID.fromString(value);
            if (!uuid.toString().equalsIgnoreCase(value)) {
                throw new IllegalArgumentException();
            }
            return uuid;
        } catch (IllegalArgumentException exception) {
            throw invalid(label + " is invalid");
        }
    }

    private static UUID canonicalUuidOrNull(String value) {
        try {
            if (value == null || !value.equals(value.trim())) {
                return null;
            }
            UUID uuid = UUID.fromString(value);
            return uuid.toString().equalsIgnoreCase(value) ? uuid : null;
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private static void validateCredential(
            String salt,
            String hash,
            String createdAt,
            int index
    ) throws IOException {
        try {
            byte[] decoded = Base64.getDecoder().decode(salt);
            if (decoded.length == 0 || decoded.length > 128) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException exception) {
            throw invalid("legacy staff record " + index
                    + " has an invalid salt");
        }
        if (!hash.matches("[0-9a-f]{64}")) {
            throw invalid("legacy staff record " + index
                    + " has an invalid hash");
        }
        if (!createdAt.isEmpty()) {
            try {
                Instant.parse(createdAt);
            } catch (DateTimeException exception) {
                throw invalid("legacy staff record " + index
                        + " has an invalid timestamp");
            }
        }
    }

    private static IOException invalid(String reason) {
        return new IOException("admin-panel.yml " + reason + ".");
    }
}
