package com.shotzok.adminpanel.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

final class AdminAuthTestFixtures {
    static final UUID STAFF_ID = UUID.fromString(
            "11111111-1111-4111-8111-111111111111");
    static final UUID OTHER_ID = UUID.fromString(
            "22222222-2222-4222-8222-222222222222");
    static final String STAFF_NAME = "FixtureStaff";
    static final String ORIGINAL_KEY = "FIXTURE-KEY-01";
    static final String SALT = "AAAAAAAAAAAAAAAAAAAAAAAA";

    private AdminAuthTestFixtures() {
    }

    static AdminAuthState emptyAuthorizedState() {
        return new AdminAuthState(
                AdminAuthState.CURRENT_SCHEMA_VERSION,
                AdminAuthState.MigrationState.complete(),
                AdminAuthState.AuthorizationMode.UUID_ONLY,
                Set.of(STAFF_ID),
                Map.of(),
                Set.of(),
                Map.of(),
                Map.of(),
                Map.of());
    }

    static AdminAuthState credentialState(boolean resetPending) {
        return new AdminAuthState(
                AdminAuthState.CURRENT_SCHEMA_VERSION,
                AdminAuthState.MigrationState.complete(),
                AdminAuthState.AuthorizationMode.UUID_ONLY,
                Set.of(STAFF_ID),
                Map.of(),
                resetPending ? Set.of(STAFF_ID) : Set.of(),
                Map.of(),
                Map.of(STAFF_ID, new AdminAuthState.IdentityRecord(
                        STAFF_NAME, List.of())),
                Map.of(STAFF_ID, new AdminAuthState.CredentialRecord(
                        SALT,
                        AdminCredentialGenerator.hash(ORIGINAL_KEY, SALT),
                        "2026-08-02T10:00:00Z")));
    }

    static String legacyYaml(String lineEnding) {
        return String.join(lineEnding, List.of(
                "# owner header",
                "security:",
                "  enabled: true",
                "  allowed-staff-uuids: []",
                "  allowed-staff:",
                "    - \"" + STAFF_NAME + "\"",
                "  reset-keys: []",
                "  remember-minutes: 240",
                "ui:",
                "  title: \"Owner title\"",
                "  lore:",
                "    - \"First line\"",
                "    - \"Second line\"",
                "staff:",
                "  " + STAFF_ID + ":",
                "    name: \"" + STAFF_NAME + "\"",
                "    salt: \"" + SALT + "\"",
                "    key-hash: \""
                        + AdminCredentialGenerator.hash(ORIGINAL_KEY, SALT)
                        + "\"",
                "    created-at: \"2026-08-02T10:00:00Z\"",
                "audit:",
                "  enabled: true",
                ""));
    }

    static Map<String, Object> unrelatedLeaves(
            org.bukkit.configuration.ConfigurationSection yaml
    ) {
        Map<String, Object> leaves = new LinkedHashMap<>();
        for (String key : yaml.getKeys(true)) {
            if (LegacyAdminAuthSnapshot.LEGACY_PATHS.stream().anyMatch(
                    path -> key.equals(path) || key.startsWith(path + "."))
                    || yaml.isConfigurationSection(key)) {
                continue;
            }
            leaves.put(key, yaml.get(key));
        }
        return leaves;
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    static String sha256(String value) {
        return sha256(value.getBytes(StandardCharsets.UTF_8));
    }
}
