package com.shotzok.adminpanel.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

class AdminPanelAuthContractTest {
    @Test
    void bundledAdminPanelContainsPolicyButNoAuthenticationState()
            throws Exception {
        InputStream input = getClass().getClassLoader()
                .getResourceAsStream("admin-panel.yml");
        assertNotNull(input);
        YamlConfiguration config = YamlConfiguration.loadConfiguration(
                new InputStreamReader(input, StandardCharsets.UTF_8));

        assertFalse(config.contains("security.allowed-staff-uuids"));
        assertFalse(config.contains("security.allowed-staff"));
        assertFalse(config.contains("security.reset-keys"));
        assertFalse(config.contains("staff"));
        assertTrue(config.getBoolean("security.enabled"));
        assertEquals(1440, config.getInt("security.remember-minutes"));
        assertFalse(config.getBoolean("security.expire-on-logout"));
        assertEquals(16, config.getInt("security.key-length"));
        assertEquals(5, config.getInt("security.max-failed-attempts"));
        assertEquals(30,
                config.getInt("security.failed-attempt-cooldown-seconds"));
        assertTrue(config.getBoolean("security.log-failed-attempts"));
        assertFalse(config.contains("messages.auth-storage-failed"));
    }

    @Test
    void noPrivateRuntimeAuthenticationYamlIsPackagedAsAResource() {
        ClassLoader loader = getClass().getClassLoader();

        assertNull(loader.getResource("admin-auth.yml"));
        assertNull(loader.getResource("data/private/admin-auth.yml"));
    }

    @Test
    void credentialHashingContractRemainsSha256SaltColonKey()
            throws Exception {
        String input = "fixture-input";
        String salt = "fixture-salt";
        String expected = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(
                        (salt + ":" + input).getBytes(StandardCharsets.UTF_8)));

        assertTrue(expected.equals(AdminCredentialGenerator.hash(input, salt)));
    }
}
