package com.shotzok.advancementxp.config;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AdvancementKeyConfigLoaderTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void validActiveConfigIsEnabledWithoutAWriteForLfAndCrLf()
            throws Exception {
        for (String separator : List.of("\n", "\r\n")) {
            Path directory = Files.createDirectory(
                    temporaryDirectory.resolve(separator.length() == 1
                            ? "lf"
                            : "crlf"));
            Path active = directory.resolve("advancement-keys.yml");
            byte[] before = activeYaml(separator)
                    .getBytes(StandardCharsets.UTF_8);
            Files.write(active, before);

            AdvancementKeyConfigLoader.LoadedConfig loaded = loader(
                    active,
                    directory.resolve("advancement-xp.yml"),
                    new ArrayList<>()).loadInitial();

            assertTrue(loaded.rewards().enabled());
            assertFalse(loaded.converted());
            assertEquals(4, loaded.rewards().keysFor(
                    "minecraft:story/mine_stone"));
            assertEquals(3, loaded.rewards().keysFor(
                    "minecraft:story/unlisted"));
            assertEquals(0, loaded.rewards().keysFor(
                    "custom:unlisted"));
            assertArrayEquals(before, Files.readAllBytes(active));
        }
    }

    @Test
    void copiedRuntimeActiveConfigIsValidatedWithoutChangingItsBytes()
            throws Exception {
        byte[] runtimeBytes = resource(
                "fixtures/advancementxp/runtime-advancement-keys.yml");
        Path active = activeFile();
        Files.write(active, runtimeBytes);

        AdvancementKeyConfigLoader.LoadedConfig loaded = loader(
                active,
                legacyFile(),
                new ArrayList<>()).loadInitial();

        assertTrue(loaded.rewards().enabled());
        assertArrayEquals(runtimeBytes, Files.readAllBytes(active));
    }

    @Test
    void malformedAndDuplicateActiveConfigsDisableWithoutRewrite()
            throws Exception {
        for (String raw : List.of(
                "schema-version: [1\n",
                "schema-version: 1\nschema-version: 1\n")) {
            Path directory = Files.createDirectory(
                    temporaryDirectory.resolve("bad-active-"
                            + Integer.toUnsignedString(raw.hashCode())));
            Path active = directory.resolve("advancement-keys.yml");
            Files.writeString(active, raw);
            String before = sha256(active);
            List<String> warnings = new ArrayList<>();

            AdvancementKeyConfigLoader.LoadedConfig loaded = loader(
                    active,
                    directory.resolve("advancement-xp.yml"),
                    warnings).loadInitial();

            assertFalse(loaded.rewards().enabled());
            assertEquals(before, sha256(active));
            assertEquals(1, warnings.size());
        }
    }

    @Test
    void emptyAndInvalidActiveRewardTablesFailClosedWithoutRewrite()
            throws Exception {
        for (String rewards : List.of(
                "  rewards: {}\n",
                "  rewards:\n    minecraft:story/test: -1\n",
                "  rewards:\n    minecraft:story/test: 2147483648\n",
                "  rewards:\n    minecraft:story/test: 1.5\n",
                "  rewards:\n    minecraft:story/test: '2'\n",
                "  rewards:\n    minecraft:story/test:\n      amount: 2\n")) {
            Path directory = Files.createDirectory(
                    temporaryDirectory.resolve("invalid-"
                            + Integer.toUnsignedString(rewards.hashCode())));
            Path active = directory.resolve("advancement-keys.yml");
            String raw = "schema-version: 1\n"
                    + "settings:\n"
                    + "  default-advancement-keys: 3\n"
                    + "advancement-keys:\n"
                    + rewards;
            Files.writeString(active, raw);
            String before = sha256(active);

            AdvancementKeyConfigLoader.LoadedConfig loaded = loader(
                    active,
                    directory.resolve("advancement-xp.yml"),
                    new ArrayList<>()).loadInitial();

            assertFalse(loaded.rewards().enabled());
            assertEquals(0, loaded.rewards().keysFor(
                    "minecraft:story/test"));
            assertEquals(before, sha256(active));
        }
    }

    @Test
    void invalidDefaultRewardShapesNeverMintImplicitKeys()
            throws Exception {
        for (String amount : List.of("-1", "2147483648", "2.5", "'3'")) {
            Path directory = Files.createDirectory(
                    temporaryDirectory.resolve("default-"
                            + Integer.toUnsignedString(amount.hashCode())));
            Path active = directory.resolve("advancement-keys.yml");
            String raw = activeYaml("\n").replace(
                    "default-advancement-keys: 3",
                    "default-advancement-keys: " + amount);
            Files.writeString(active, raw);
            String before = sha256(active);

            AdvancementKeyConfigLoader.LoadedConfig loaded = loader(
                    active,
                    directory.resolve("advancement-xp.yml"),
                    new ArrayList<>()).loadInitial();

            assertFalse(loaded.rewards().enabled());
            assertEquals(0, loaded.rewards().keysFor(
                    "minecraft:story/unlisted"));
            assertEquals(before, sha256(active));
        }
    }

    @Test
    void validLegacyConfigConvertsOnceAndPreservesItsBytes()
            throws Exception {
        Path active = activeFile();
        Path legacy = legacyFile();
        byte[] sourceBytes = legacyYaml("\r\n")
                .getBytes(StandardCharsets.UTF_8);
        Files.write(legacy, sourceBytes);
        String sourceHash = sha256(legacy);

        AdvancementKeyConfigLoader.LoadedConfig loaded = loader(
                active,
                legacy,
                new ArrayList<>()).loadInitial();

        assertTrue(loaded.converted());
        assertTrue(loaded.rewards().enabled());
        assertTrue(Files.isRegularFile(active));
        assertEquals(sourceHash, sha256(legacy));
        assertEquals(0, loaded.rewards().keysFor("minecraft:test/zero"));
        assertEquals(1, loaded.rewards().keysFor("minecraft:test/one"));
        assertEquals(1, loaded.rewards().keysFor("minecraft:test/four"));
        assertEquals(1, loaded.rewards().keysFor("minecraft:test/five"));
        assertEquals(1, loaded.rewards().keysFor("minecraft:test/fourteen"));
        assertEquals(2, loaded.rewards().keysFor("minecraft:test/fifteen"));
        assertEquals(3, loaded.rewards().keysFor("minecraft:test/defaulted"));
        AdvancementKeyRewards.fromActive(loaded.yaml());
    }

    @Test
    void malformedOrEmptyLegacySourceCreatesNoActiveTarget()
            throws Exception {
        for (String raw : List.of(
                "settings: [broken\n",
                "settings:\n  default-advancement-xp: 25\n"
                        + "advancement-xp:\n  rewards: {}\n")) {
            Path directory = Files.createDirectory(
                    temporaryDirectory.resolve("bad-legacy-"
                            + Integer.toUnsignedString(raw.hashCode())));
            Path active = directory.resolve("advancement-keys.yml");
            Path legacy = directory.resolve("advancement-xp.yml");
            Files.writeString(legacy, raw);
            String sourceHash = sha256(legacy);

            AdvancementKeyConfigLoader.LoadedConfig loaded = loader(
                    active,
                    legacy,
                    new ArrayList<>()).loadInitial();

            assertFalse(loaded.rewards().enabled());
            assertFalse(Files.exists(active));
            assertEquals(sourceHash, sha256(legacy));
        }
    }

    @Test
    void invalidLegacyRewardAmountsCreateNoActiveTarget()
            throws Exception {
        for (String amount : List.of("-1", "2147483648", "1.5", "'5'")) {
            Path directory = Files.createDirectory(
                    temporaryDirectory.resolve("legacy-value-"
                            + Integer.toUnsignedString(amount.hashCode())));
            Path active = directory.resolve("advancement-keys.yml");
            Path legacy = directory.resolve("advancement-xp.yml");
            String raw = legacyYaml("\n").replace(
                    "minecraft:test/one: 1",
                    "minecraft:test/one: " + amount);
            Files.writeString(legacy, raw);
            String sourceHash = sha256(legacy);

            AdvancementKeyConfigLoader.LoadedConfig loaded = loader(
                    active,
                    legacy,
                    new ArrayList<>()).loadInitial();

            assertFalse(loaded.rewards().enabled());
            assertFalse(Files.exists(active));
            assertEquals(sourceHash, sha256(legacy));
        }
    }

    @Test
    void bothConfigsMissingDisablesRewardsWithoutInventingFiles() {
        Path active = activeFile();
        Path legacy = legacyFile();

        AdvancementKeyConfigLoader.LoadedConfig loaded = loader(
                active,
                legacy,
                new ArrayList<>()).loadInitial();

        assertFalse(loaded.rewards().enabled());
        assertFalse(Files.exists(active));
        assertFalse(Files.exists(legacy));
    }

    @Test
    void freshInstallWritesTheBundledTableWhenNeitherConfigExists() throws Exception {
        Path active = activeFile();
        Path legacy = legacyFile();
        byte[] bundled = resource("advancement-keys.yml");
        List<String> warnings = new ArrayList<>();

        AdvancementKeyConfigLoader.LoadedConfig loaded = new AdvancementKeyConfigLoader(
                active, legacy, warnings::add, () -> bundled.clone()).loadInitial();

        assertTrue(loaded.rewards().enabled(), String.valueOf(warnings));
        assertFalse(loaded.converted());
        assertEquals(2, loaded.rewards().keysFor("minecraft:story/mine_stone"));
        assertArrayEquals(bundled, Files.readAllBytes(active));
        assertFalse(Files.exists(legacy));
        assertTrue(warnings.isEmpty(), String.valueOf(warnings));
    }

    @Test
    void liveLegacyTableStillWinsOverTheBundledDefault() throws Exception {
        Path active = activeFile();
        Path legacy = legacyFile();
        Files.writeString(legacy, legacyYaml("\n"), StandardCharsets.UTF_8);

        AdvancementKeyConfigLoader.LoadedConfig loaded = new AdvancementKeyConfigLoader(
                active, legacy, ignored -> { }, () -> resource("advancement-keys.yml")).loadInitial();

        assertTrue(loaded.converted());
        assertTrue(loaded.rewards().enabled());
    }

    @Test
    void invalidBundledDefaultFailsClosedWithoutWriting() {
        Path active = activeFile();
        List<String> warnings = new ArrayList<>();

        AdvancementKeyConfigLoader.LoadedConfig loaded = new AdvancementKeyConfigLoader(
                active, legacyFile(), warnings::add,
                () -> "advancement-keys:\n  rewards: {}\n".getBytes(StandardCharsets.UTF_8)).loadInitial();

        assertFalse(loaded.rewards().enabled());
        assertFalse(Files.exists(active));
        assertEquals(1, warnings.size());
    }

    @Test
    void validActiveConfigTakesPrecedenceOverMalformedLegacySource()
            throws Exception {
        Path active = activeFile();
        Path legacy = legacyFile();
        Files.writeString(active, activeYaml("\n"));
        Files.writeString(legacy, "settings: [broken\n");
        String activeHash = sha256(active);
        String legacyHash = sha256(legacy);

        AdvancementKeyConfigLoader.LoadedConfig loaded = loader(
                active,
                legacy,
                new ArrayList<>()).loadInitial();

        assertTrue(loaded.rewards().enabled());
        assertFalse(loaded.converted());
        assertEquals(activeHash, sha256(active));
        assertEquals(legacyHash, sha256(legacy));
    }

    @Test
    void failedAtomicGenerationLeavesNoTargetAndPreservesSource()
            throws Exception {
        Path active = activeFile();
        Path legacy = legacyFile();
        Files.writeString(legacy, legacyYaml("\n"));
        String sourceHash = sha256(legacy);
        AdvancementKeyConfigLoader loader = new AdvancementKeyConfigLoader(
                active,
                legacy,
                ignored -> { },
                (target, contents) -> {
                    throw new IOException("forced atomic failure");
                });

        AdvancementKeyConfigLoader.LoadedConfig loaded = loader.loadInitial();

        assertFalse(loaded.rewards().enabled());
        assertFalse(Files.exists(active));
        assertEquals(sourceHash, sha256(legacy));
    }

    @Test
    void reloadFailureRetainsLastValidatedRewardsAndInvalidBytes()
            throws Exception {
        Path active = activeFile();
        Files.writeString(active, activeYaml("\n"));
        List<String> warnings = new ArrayList<>();
        AdvancementKeyConfigLoader loader = loader(
                active,
                legacyFile(),
                warnings);
        AdvancementKeyConfigLoader.LoadedConfig initial =
                loader.loadInitial();
        byte[] invalid = "schema-version: [broken\n"
                .getBytes(StandardCharsets.UTF_8);
        Files.write(active, invalid);

        assertFalse(loader.reload());

        assertEquals(4, loader.active().rewards().keysFor(
                "minecraft:story/mine_stone"));
        assertEquals(initial.rewards(), loader.active().rewards());
        assertArrayEquals(invalid, Files.readAllBytes(active));
        assertTrue(warnings.stream().anyMatch(
                warning -> warning.contains("previous validated")));
    }

    @Test
    void restartAfterConversionNeverReadsOrRewritesLegacyAgain()
            throws Exception {
        Path active = activeFile();
        Path legacy = legacyFile();
        Files.writeString(legacy, legacyYaml("\n"));
        AdvancementKeyConfigLoader first = loader(
                active,
                legacy,
                new ArrayList<>());
        assertTrue(first.loadInitial().converted());
        byte[] converted = Files.readAllBytes(active);
        Files.writeString(legacy, "settings: [now-invalid\n");
        String legacyHash = sha256(legacy);

        AdvancementKeyConfigLoader.LoadedConfig restarted = loader(
                active,
                legacy,
                new ArrayList<>()).loadInitial();

        assertFalse(restarted.converted());
        assertTrue(restarted.rewards().enabled());
        assertArrayEquals(converted, Files.readAllBytes(active));
        assertEquals(legacyHash, sha256(legacy));
    }

    @Test
    void conversionUsesTheExistingFloatRoundingRuleAtLargeValues()
            throws Exception {
        assertEquals(0, AdvancementKeyRewards.legacyXpToKeys(0));
        assertEquals(1, AdvancementKeyRewards.legacyXpToKeys(1));
        assertEquals(1, AdvancementKeyRewards.legacyXpToKeys(14));
        assertEquals(2, AdvancementKeyRewards.legacyXpToKeys(15));
        assertEquals(214_748_368, AdvancementKeyRewards.legacyXpToKeys(
                Integer.MAX_VALUE));
    }

    private AdvancementKeyConfigLoader loader(
            Path active,
            Path legacy,
            List<String> warnings
    ) {
        return new AdvancementKeyConfigLoader(
                active,
                legacy,
                warnings::add);
    }

    private Path activeFile() {
        return temporaryDirectory.resolve("advancement-keys.yml");
    }

    private Path legacyFile() {
        return temporaryDirectory.resolve("advancement-xp.yml");
    }

    private static String activeYaml(String separator) {
        return String.join(separator, List.of(
                "schema-version: 1",
                "settings:",
                "  default-advancement-keys: 3",
                "  ignore-advancements:",
                "    - minecraft:recipes/",
                "advancement-keys:",
                "  rewards:",
                "    minecraft:story/mine_stone: 4",
                "    minecraft:story/disabled: 0",
                ""));
    }

    private static String legacyYaml(String separator) {
        return String.join(separator, List.of(
                "settings:",
                "  default-advancement-xp: 25",
                "  ignore-advancements:",
                "    - minecraft:recipes/",
                "advancement-xp:",
                "  rewards:",
                "    minecraft:test/zero: 0",
                "    minecraft:test/one: 1",
                "    minecraft:test/four: 4",
                "    minecraft:test/five: 5",
                "    minecraft:test/fourteen: 14",
                "    minecraft:test/fifteen: 15",
                ""));
    }

    private static String sha256(Path path) throws Exception {
        return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256")
                        .digest(Files.readAllBytes(path)));
    }

    private static byte[] resource(String name) throws IOException {
        try (InputStream input = AdvancementKeyConfigLoaderTest.class
                .getClassLoader()
                .getResourceAsStream(name)) {
            if (input == null) {
                throw new IOException("Missing test resource " + name);
            }
            return input.readAllBytes();
        }
    }
}
