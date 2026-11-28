package com.shotzok.adminpanel.auth;

import com.shotzok.core.StrictYamlConfigLoader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

final class AdminAuthYamlCodec {
    private static final int MAX_RECORDS = 10_000;
    private static final Set<String> ROOT_KEYS = Set.of(
            "schema-version",
            "migration",
            "authorization",
            "reset-requests",
            "identities",
            "credentials");

    AdminAuthState load(Path source) throws IOException {
        return decode(StrictYamlConfigLoader.load(source));
    }

    AdminAuthState decode(StrictYamlConfigLoader.LoadedYaml loaded)
            throws IOException {
        YamlConfiguration yaml = loaded.yaml();
        requireExactKeys(yaml, ROOT_KEYS, "root");

        int schemaVersion = requireInteger(yaml, "schema-version", "root");
        if (schemaVersion != AdminAuthState.CURRENT_SCHEMA_VERSION) {
            throw invalid("schema version is unsupported");
        }

        ConfigurationSection migration = requireSection(
                yaml, "migration", "root");
        requireExactKeys(
                migration,
                Set.of("state", "legacy-state-fingerprint"),
                "migration");
        AdminAuthState.MigrationState migrationState = migrationState(
                requireString(migration, "state", "migration"),
                requireString(
                        migration,
                        "legacy-state-fingerprint",
                        "migration"));

        ConfigurationSection authorization = requireSection(
                yaml, "authorization", "root");
        requireExactKeys(
                authorization,
                Set.of("mode", "uuids", "legacy-names"),
                "authorization");
        AdminAuthState.AuthorizationMode mode = enumValue(
                AdminAuthState.AuthorizationMode.class,
                requireString(authorization, "mode", "authorization"),
                "authorization mode");
        Set<UUID> authorizedUuids = uuidSet(
                requireStringList(authorization, "uuids", "authorization"),
                "authorization UUID list");
        Map<String, String> legacyNames = nameMap(
                requireStringList(
                        authorization,
                        "legacy-names",
                        "authorization"),
                "authorization legacy-name list");

        ConfigurationSection resets = requireSection(
                yaml, "reset-requests", "root");
        requireExactKeys(
                resets,
                Set.of("uuids", "legacy-names"),
                "reset requests");
        Set<UUID> resetUuids = uuidSet(
                requireStringList(resets, "uuids", "reset requests"),
                "reset UUID list");
        Map<String, String> resetNames = nameMap(
                requireStringList(resets, "legacy-names", "reset requests"),
                "reset legacy-name list");

        Map<UUID, AdminAuthState.IdentityRecord> identities = identities(
                requireSection(yaml, "identities", "root"));
        Map<UUID, AdminAuthState.CredentialRecord> credentials = credentials(
                requireSection(yaml, "credentials", "root"));

        try {
            return new AdminAuthState(
                    schemaVersion,
                    migrationState,
                    mode,
                    authorizedUuids,
                    legacyNames,
                    resetUuids,
                    resetNames,
                    identities,
                    credentials);
        } catch (IllegalArgumentException exception) {
            throw invalid("auth records are internally inconsistent");
        }
    }

    String encode(AdminAuthState state) {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("schema-version", state.schemaVersion());

        ConfigurationSection migration = yaml.createSection("migration");
        migration.set("state", state.migration().status().name());
        migration.set(
                "legacy-state-fingerprint",
                state.migration().legacyStateFingerprint());

        ConfigurationSection authorization = yaml.createSection("authorization");
        authorization.set("mode", state.authorizationMode().name());
        authorization.set("uuids", sortedUuids(state.authorizedUuids()));
        authorization.set(
                "legacy-names",
                sortedNames(state.legacyAuthorizedNames()));

        ConfigurationSection resets = yaml.createSection("reset-requests");
        resets.set("uuids", sortedUuids(state.pendingResetUuids()));
        resets.set("legacy-names", sortedNames(state.pendingResetNames()));

        ConfigurationSection identities = yaml.createSection("identities");
        state.identities().entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(entry -> {
                    ConfigurationSection identity = identities.createSection(
                            entry.getKey().toString());
                    identity.set("current-name", entry.getValue().currentName());
                    identity.set(
                            "historical-names",
                            entry.getValue().historicalNames());
                });

        ConfigurationSection credentials = yaml.createSection("credentials");
        state.credentials().entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(entry -> {
                    ConfigurationSection credential = credentials.createSection(
                            entry.getKey().toString());
                    credential.set("salt", entry.getValue().salt());
                    credential.set("key-hash", entry.getValue().keyHash());
                    credential.set("created-at", entry.getValue().createdAt());
                });
        return yaml.saveToString();
    }

    String fingerprint(AdminAuthState state) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return java.util.HexFormat.of().formatHex(digest.digest(
                    encode(state.withoutMigrationProgress())
                            .getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable.", exception);
        }
    }

    private Map<UUID, AdminAuthState.IdentityRecord> identities(
            ConfigurationSection section
    ) throws IOException {
        bounded(section.getKeys(false).size(), "identity record count");
        Map<UUID, AdminAuthState.IdentityRecord> identities =
                new LinkedHashMap<>();
        int index = 0;
        for (String key : sortedKeys(section)) {
            index++;
            UUID uuid = parseUuid(key, "identity record key");
            ConfigurationSection identity = requireSection(
                    section, key, "identity record " + index);
            requireExactKeys(
                    identity,
                    Set.of("current-name", "historical-names"),
                    "identity record " + index);
            try {
                AdminAuthState.IdentityRecord previous = identities.put(
                        uuid, new AdminAuthState.IdentityRecord(
                        requireString(
                                identity,
                                "current-name",
                                "identity record " + index),
                        requireStringList(
                                identity,
                                "historical-names",
                                "identity record " + index)));
                if (previous != null) {
                    throw invalid("identity records contain a duplicate UUID");
                }
            } catch (IllegalArgumentException exception) {
                throw invalid("identity record " + index + " is invalid");
            }
        }
        return identities;
    }

    private Map<UUID, AdminAuthState.CredentialRecord> credentials(
            ConfigurationSection section
    ) throws IOException {
        bounded(section.getKeys(false).size(), "credential record count");
        Map<UUID, AdminAuthState.CredentialRecord> credentials =
                new LinkedHashMap<>();
        int index = 0;
        for (String key : sortedKeys(section)) {
            index++;
            UUID uuid = parseUuid(key, "credential record key");
            ConfigurationSection credential = requireSection(
                    section, key, "credential record " + index);
            requireExactKeys(
                    credential,
                    Set.of("salt", "key-hash", "created-at"),
                    "credential record " + index);
            String salt = requireString(
                    credential, "salt", "credential record " + index);
            String keyHash = requireString(
                    credential, "key-hash", "credential record " + index);
            String createdAt = requireString(
                    credential, "created-at", "credential record " + index);
            validateSalt(salt, index);
            validateCreatedAt(createdAt, index);
            try {
                AdminAuthState.CredentialRecord previous = credentials.put(
                        uuid,
                        new AdminAuthState.CredentialRecord(
                                salt, keyHash, createdAt));
                if (previous != null) {
                    throw invalid("credential records contain a duplicate UUID");
                }
            } catch (IllegalArgumentException exception) {
                throw invalid("credential record " + index + " is invalid");
            }
        }
        return credentials;
    }

    private static AdminAuthState.MigrationState migrationState(
            String status,
            String fingerprint
    ) throws IOException {
        AdminAuthState.MigrationState.Status parsed = enumValue(
                AdminAuthState.MigrationState.Status.class,
                status,
                "migration state");
        try {
            return new AdminAuthState.MigrationState(parsed, fingerprint);
        } catch (IllegalArgumentException exception) {
            throw invalid("migration state is inconsistent");
        }
    }

    private static Map<String, String> nameMap(
            List<String> values,
            String label
    ) throws IOException {
        bounded(values.size(), label);
        try {
            return AdminAuthState.names(values);
        } catch (IllegalArgumentException exception) {
            throw invalid(label + " is invalid");
        }
    }

    private static Set<UUID> uuidSet(List<String> values, String label)
            throws IOException {
        bounded(values.size(), label);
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
            throw invalid(label + " contains an invalid UUID");
        }
    }

    private static void validateSalt(String salt, int index)
            throws IOException {
        try {
            byte[] decoded = Base64.getDecoder().decode(salt);
            if (decoded.length == 0 || decoded.length > 128) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException exception) {
            throw invalid("credential record " + index + " has an invalid salt");
        }
    }

    private static void validateCreatedAt(String createdAt, int index)
            throws IOException {
        if (createdAt.isEmpty()) {
            return;
        }
        try {
            Instant.parse(createdAt);
        } catch (DateTimeException exception) {
            throw invalid(
                    "credential record " + index + " has an invalid timestamp");
        }
    }

    private static ConfigurationSection requireSection(
            ConfigurationSection parent,
            String key,
            String label
    ) throws IOException {
        ConfigurationSection section = parent.getConfigurationSection(key);
        if (section == null) {
            throw invalid(label + " must contain a mapping at " + key);
        }
        return section;
    }

    private static List<String> requireStringList(
            ConfigurationSection parent,
            String key,
            String label
    ) throws IOException {
        Object raw = parent.get(key);
        if (!(raw instanceof List<?> list)) {
            throw invalid(label + " must contain a list at " + key);
        }
        List<String> strings = new ArrayList<>(list.size());
        for (Object value : list) {
            if (!(value instanceof String string)) {
                throw invalid(label + " contains a non-string list item");
            }
            strings.add(string);
        }
        return strings;
    }

    private static String requireString(
            ConfigurationSection parent,
            String key,
            String label
    ) throws IOException {
        Object raw = parent.get(key);
        if (!(raw instanceof String string)) {
            throw invalid(label + " must contain text at " + key);
        }
        return string;
    }

    private static int requireInteger(
            ConfigurationSection parent,
            String key,
            String label
    ) throws IOException {
        Object raw = parent.get(key);
        if (!(raw instanceof Byte)
                && !(raw instanceof Short)
                && !(raw instanceof Integer)
                && !(raw instanceof Long)) {
            throw invalid(label + " must contain an integer at " + key);
        }
        Number number = (Number) raw;
        if (number.longValue() != number.intValue()) {
            throw invalid(label + " must contain an integer at " + key);
        }
        return number.intValue();
    }

    private static void requireExactKeys(
            ConfigurationSection section,
            Set<String> expected,
            String label
    ) throws IOException {
        if (!section.getKeys(false).equals(expected)) {
            throw invalid(label + " contains missing or unsupported fields");
        }
    }

    private static <E extends Enum<E>> E enumValue(
            Class<E> type,
            String value,
            String label
    ) throws IOException {
        try {
            return Enum.valueOf(type, value);
        } catch (IllegalArgumentException exception) {
            throw invalid(label + " is invalid");
        }
    }

    private static void bounded(int size, String label) throws IOException {
        if (size > MAX_RECORDS) {
            throw invalid(label + " exceeds the safe record limit");
        }
    }

    private static List<String> sortedUuids(Set<UUID> values) {
        return values.stream().map(UUID::toString).sorted().toList();
    }

    private static List<String> sortedNames(Map<String, String> values) {
        return values.values().stream()
                .sorted(String.CASE_INSENSITIVE_ORDER.thenComparing(
                        Comparator.naturalOrder()))
                .toList();
    }

    private static List<String> sortedKeys(ConfigurationSection section) {
        return section.getKeys(false).stream().sorted().toList();
    }

    private static IOException invalid(String reason) {
        return new IOException("admin-auth.yml " + reason + ".");
    }
}
