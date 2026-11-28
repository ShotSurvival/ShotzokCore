package com.shotzok.adminpanel.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.core.StrictYamlConfigLoader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AdminAuthYamlCodecTest {
    @TempDir
    Path temporaryFolder;

    private final AdminAuthYamlCodec codec = new AdminAuthYamlCodec();

    @Test
    void validPrivateSnapshotRoundTripsExactlyByMeaning() throws Exception {
        AdminAuthState expected = AdminAuthTestFixtures.credentialState(true);
        String encoded = codec.encode(expected);

        AdminAuthState decoded = codec.decode(
                StrictYamlConfigLoader.parse("admin-auth.yml", encoded));

        assertEquals(expected, decoded);
        assertEquals(codec.fingerprint(expected), codec.fingerprint(decoded));
    }

    @Test
    void malformedAndDuplicateYamlAreRejected() {
        assertThrows(IOException.class, () -> codec.decode(
                StrictYamlConfigLoader.parse(
                        "admin-auth.yml", "schema-version: [1\n")));
        assertThrows(IOException.class, () -> codec.decode(
                StrictYamlConfigLoader.parse(
                        "admin-auth.yml",
                        "schema-version: 1\nschema-version: 1\n")));
    }

    @Test
    void emptySequenceAndInvalidSchemaRootsAreRejected() {
        assertThrows(IOException.class, () -> StrictYamlConfigLoader.parse(
                "admin-auth.yml", ""));
        assertThrows(IOException.class, () -> StrictYamlConfigLoader.parse(
                "admin-auth.yml", "- one\n"));

        String encoded = codec.encode(AdminAuthState.empty())
                .replaceFirst("schema-version: 1", "schema-version: 999");
        assertThrows(IOException.class, () -> codec.decode(
                StrictYamlConfigLoader.parse("admin-auth.yml", encoded)));

        String fractional = codec.encode(AdminAuthState.empty())
                .replaceFirst("schema-version: 1", "schema-version: 1.5");
        assertThrows(IOException.class, () -> codec.decode(
                StrictYamlConfigLoader.parse("admin-auth.yml", fractional)));
    }

    @Test
    void aliasesAreRejectedBeforePrivateSchemaParsing() {
        assertThrows(IOException.class, () -> codec.decode(
                StrictYamlConfigLoader.parse(
                        "admin-auth.yml",
                        "schema-version: 1\n"
                                + "migration: &migration\n"
                                + "  state: COMPLETE\n"
                                + "  legacy-state-fingerprint: ''\n"
                                + "copy: *migration\n")));
    }

    @Test
    void directoryAndSymlinkDestinationsAreRejected() throws Exception {
        assertThrows(IOException.class, () -> AdminAuthStore.open(
                temporaryFolder,
                AdminAuthWarningSink.ignoring(),
                new SecureRandom()));

        Path target = temporaryFolder.resolve("target");
        Files.createDirectory(target);
        Path link = temporaryFolder.resolve("admin-auth.yml");
        try {
            FileLinkTestSupport.createDirectoryLink(link, target);
            assertTrue(Files.isSymbolicLink(link)
                    || !Files.isRegularFile(
                    link, java.nio.file.LinkOption.NOFOLLOW_LINKS));
            assertThrows(IOException.class, () -> AdminAuthStore.open(
                    link,
                    AdminAuthWarningSink.ignoring(),
                    new SecureRandom()));
        } finally {
            Files.deleteIfExists(link);
        }
    }

    @Test
    void unknownFieldsAndSensitiveValuesNeverEnterWarningChannel()
            throws Exception {
        String syntheticSecret = "SYNTHETIC-NOT-FOR-LOGGING";
        Path file = temporaryFolder.resolve("admin-auth.yml");
        String invalid = codec.encode(AdminAuthState.empty())
                + "unexpected: \"" + syntheticSecret + "\"\n";
        Files.writeString(file, invalid);
        java.util.List<AdminAuthWarning> warnings = new java.util.ArrayList<>();

        assertThrows(IOException.class, () -> AdminAuthStore.open(
                file, warnings::add, new SecureRandom()));

        assertTrue(warnings.isEmpty());
        assertFalse(warnings.toString().contains(syntheticSecret));
    }
}
