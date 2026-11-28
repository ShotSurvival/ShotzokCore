package com.shotzok.adminpanel.auth;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.shotzok.core.StrictYamlConfigLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class LegacyAdminAuthCleanerTest {
    @TempDir
    Path temporaryFolder;

    @ParameterizedTest
    @ValueSource(strings = {"\n", "\r\n"})
    void removesOnlyApprovedPathsAndPreservesLfOrCrLfBytes(
            String lineEnding
    ) throws Exception {
        String raw = AdminAuthTestFixtures.legacyYaml(lineEnding);
        Path source = temporaryFolder.resolve("admin-panel.yml");
        Files.writeString(source, raw, StandardCharsets.UTF_8);
        LegacyAdminAuthSnapshot snapshot =
                LegacyAdminAuthSnapshot.load(source);

        String cleaned = new LegacyAdminAuthCleaner().remove(
                snapshot.loaded().raw(), snapshot.presentLegacyPaths());
        String expected = String.join(lineEnding, List.of(
                "# owner header",
                "security:",
                "  enabled: true",
                "  remember-minutes: 240",
                "ui:",
                "  title: \"Owner title\"",
                "  lore:",
                "    - \"First line\"",
                "    - \"Second line\"",
                "audit:",
                "  enabled: true",
                ""));

        assertArrayEquals(
                expected.getBytes(StandardCharsets.UTF_8),
                cleaned.getBytes(StandardCharsets.UTF_8));
        var yaml = StrictYamlConfigLoader.parse(
                "admin-panel.yml", cleaned).yaml();
        for (String path : LegacyAdminAuthSnapshot.LEGACY_PATHS) {
            assertFalse(yaml.contains(path));
        }
        if (lineEnding.equals("\r\n")) {
            assertFalse(cleaned.replace("\r\n", "").contains("\n"));
        } else {
            assertFalse(cleaned.contains("\r"));
        }
    }
}
