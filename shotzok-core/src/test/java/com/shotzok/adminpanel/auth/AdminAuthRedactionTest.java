package com.shotzok.adminpanel.auth;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.core.StrictYamlConfigLoader;
import java.io.IOException;
import java.security.SecureRandom;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class AdminAuthRedactionTest {
    @Test
    void authenticationRecordStringRepresentationsAreRedacted() {
        AdminAuthState state = AdminAuthTestFixtures.credentialState(false);
        String stateText = state.toString();
        String identityText = state.identities()
                .get(AdminAuthTestFixtures.STAFF_ID).toString();
        String credentialText = state.credentials()
                .get(AdminAuthTestFixtures.STAFF_ID).toString();
        AdminCredentialGenerator.GeneratedCredential generated =
                new AdminCredentialGenerator(new SecureRandom())
                        .generate(16, Instant.parse("2026-08-02T12:00:00Z"));

        assertFalse(stateText.contains(AdminAuthTestFixtures.STAFF_NAME));
        assertFalse(stateText.contains(AdminAuthTestFixtures.SALT));
        assertFalse(identityText.contains(AdminAuthTestFixtures.STAFF_NAME));
        assertFalse(credentialText.contains(AdminAuthTestFixtures.SALT));
        assertFalse(generated.toString().contains(generated.rawKey()));
        assertTrue(stateText.contains("credentialCount=1"));
    }

    @Test
    void validationMessagesNeverContainRejectedSensitiveValue()
            throws Exception {
        String syntheticSecret = "SYNTHETIC-SENSITIVE-VALUE";
        String encoded = new AdminAuthYamlCodec()
                .encode(AdminAuthTestFixtures.credentialState(false))
                .replace(AdminAuthTestFixtures.SALT, syntheticSecret);

        IOException failure;
        try {
            new AdminAuthYamlCodec().decode(
                    StrictYamlConfigLoader.parse("admin-auth.yml", encoded));
            throw new AssertionError("Invalid sensitive fixture was accepted.");
        } catch (IOException exception) {
            failure = exception;
        }

        assertFalse(failure.getMessage().contains(syntheticSecret));
    }
}
