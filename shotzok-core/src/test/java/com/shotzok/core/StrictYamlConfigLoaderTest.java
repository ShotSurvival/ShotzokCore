package com.shotzok.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StrictYamlConfigLoaderTest {
    @TempDir
    Path temporaryFolder;

    @Test
    void validMappingLoadsFromOneExactRawSnapshot() throws Exception {
        String raw = "# owner comment\nfeature:\n  enabled: true\n  name: \"Custom\"\n";
        Path source = temporaryFolder.resolve("settings.yml");
        Files.writeString(source, raw);

        StrictYamlConfigLoader.LoadedYaml loaded =
                StrictYamlConfigLoader.load(source);

        assertEquals(raw, loaded.raw());
        assertTrue(loaded.yaml().getBoolean("feature.enabled"));
        assertEquals("Custom", loaded.yaml().getString("feature.name"));
    }

    @Test
    void duplicateKeysAreRejected() {
        assertThrows(IOException.class, () -> StrictYamlConfigLoader.parse(
                "fixture.yml",
                "feature:\n  enabled: true\n  enabled: false\n"));
    }

    @Test
    void malformedYamlIsRejected() {
        assertThrows(IOException.class, () -> StrictYamlConfigLoader.parse(
                "fixture.yml",
                "feature:\n  enabled: [true\n"));
    }

    @Test
    void aliasesAreRejected() {
        assertThrows(IOException.class, () -> StrictYamlConfigLoader.parse(
                "fixture.yml",
                "base: &base\n  enabled: true\ncopy: *base\n"));
    }

    @Test
    void emptyAndSequenceRootsAreRejected() {
        assertThrows(IOException.class, () -> StrictYamlConfigLoader.parse(
                "empty.yml", ""));
        assertThrows(IOException.class, () -> StrictYamlConfigLoader.parse(
                "empty-mapping.yml", "{}\n"));
        assertThrows(IOException.class, () -> StrictYamlConfigLoader.parse(
                "sequence.yml", "- one\n- two\n"));
    }

    @Test
    void configuredCodePointLimitIsEnforced() {
        assertThrows(IOException.class, () -> StrictYamlConfigLoader.parse(
                "large.yml", "value: 1234567890\n", 8));
    }

    @Test
    void invalidUtf8FileIsRejected() throws Exception {
        Path source = temporaryFolder.resolve("invalid.yml");
        Files.write(source, new byte[]{'a', ':', ' ', (byte) 0xC3, 0x28});

        assertThrows(IOException.class, () -> StrictYamlConfigLoader.load(source));
    }

    @Test
    void directoriesAreRejectedAsConfigSources() throws Exception {
        Path source = temporaryFolder.resolve("settings.yml");
        Files.createDirectory(source);

        assertThrows(IOException.class, () -> StrictYamlConfigLoader.load(source));
    }
}
