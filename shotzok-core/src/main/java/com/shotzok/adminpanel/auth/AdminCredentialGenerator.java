package com.shotzok.adminpanel.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Objects;

final class AdminCredentialGenerator {
    private static final String KEY_CHARACTERS =
            "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private final SecureRandom random;

    AdminCredentialGenerator(SecureRandom random) {
        this.random = Objects.requireNonNull(random, "random");
    }

    GeneratedCredential generate(int configuredLength, Instant createdAt) {
        int length = Math.max(8, configuredLength);
        StringBuilder key = new StringBuilder(length);
        for (int index = 0; index < length; index++) {
            key.append(KEY_CHARACTERS.charAt(
                    random.nextInt(KEY_CHARACTERS.length())));
        }
        byte[] saltBytes = new byte[18];
        random.nextBytes(saltBytes);
        String salt = Base64.getEncoder().encodeToString(saltBytes);
        String rawKey = key.toString();
        return new GeneratedCredential(
                rawKey,
                new AdminAuthState.CredentialRecord(
                        salt,
                        hash(rawKey, salt),
                        Objects.requireNonNull(createdAt, "createdAt").toString()));
    }

    static boolean matches(
            String input,
            AdminAuthState.CredentialRecord credential
    ) {
        Objects.requireNonNull(credential, "credential");
        byte[] expected = credential.keyHash().getBytes(StandardCharsets.UTF_8);
        byte[] actual = hash(input == null ? "" : input, credential.salt())
                .getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(expected, actual);
    }

    static String hash(String key, String salt) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(
                    (salt + ":" + key).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable.", exception);
        }
    }

    record GeneratedCredential(
            String rawKey,
            AdminAuthState.CredentialRecord storedCredential
    ) {
        GeneratedCredential {
            Objects.requireNonNull(rawKey, "rawKey");
            Objects.requireNonNull(storedCredential, "storedCredential");
        }

        @Override
        public String toString() {
            return "GeneratedCredential[REDACTED]";
        }
    }
}
