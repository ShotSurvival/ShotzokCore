package com.shotzok.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class OwnerConfigLoaderTest {
    private static final OwnerConfigLoader.ConfigMigration NO_MIGRATION =
            (current, defaults) -> {
            };

    @TempDir
    Path temporaryFolder;

    @Test
    void reviewedCohortContainsNineDistinctOwnerConfigProfiles() {
        assertEquals(9, OwnerConfigProfile.A4_1_COHORT.size());
        assertEquals(
                9,
                new HashSet<>(OwnerConfigProfile.A4_1_COHORT.stream()
                        .map(OwnerConfigProfile::resourceName)
                        .toList()).size());
    }

    @Test
    void controlCohortContainsEightDistinctOwnerConfigProfiles() {
        assertEquals(8, OwnerConfigProfile.A4_2_COHORT.size());
        assertEquals(
                8,
                new HashSet<>(OwnerConfigProfile.A4_2_COHORT.stream()
                        .map(OwnerConfigProfile::resourceName)
                        .toList()).size());
    }

    @Test
    void economyCohortContainsEightDistinctOwnerConfigProfiles() {
        assertEquals(8, OwnerConfigProfile.A4_3_COHORT.size());
        assertEquals(
                8,
                new HashSet<>(OwnerConfigProfile.A4_3_COHORT.stream()
                        .map(OwnerConfigProfile::resourceName)
                        .toList()).size());
    }

    @Test
    void finalLoaderCohortContainsAfkRewardsUpdateBookAndAnalyticsProfiles() {
        assertEquals(List.of(OwnerConfigProfile.AFK_REWARDS,
                        OwnerConfigProfile.UPDATE_BOOK,
                        OwnerConfigProfile.ANALYTICS),
                OwnerConfigProfile.A4_4_COHORT);
    }

    @ParameterizedTest(name = "{0}: valid first install")
    @MethodSource("cohortSpecs")
    void validFirstInstallCreatesStrictConfigAndPublishesIt(CohortSpec spec)
            throws Exception {
        Path file = configFile(spec);
        OwnerConfigLoader loader = loader(file, spec);

        YamlConfiguration active = loader.loadInitial();

        assertSame(active, loader.active());
        assertNotNull(StrictYamlConfigLoader.load(file));
    }

    @ParameterizedTest(name = "{0}: valid reload")
    @MethodSource("cohortSpecs")
    void validReloadPublishesCandidateWithoutRewritingIt(CohortSpec spec)
            throws Exception {
        Path file = configFile(spec);
        OwnerConfigLoader loader = loader(file, spec);
        loader.loadInitial();
        String current = Files.readString(file, StandardCharsets.UTF_8);
        String candidate = current
                + (current.endsWith("\n") ? "" : "\n")
                + "a4-reload-test:\n"
                + "  value: accepted\n";
        byte[] expected = candidate.getBytes(StandardCharsets.UTF_8);
        Files.write(file, expected);
        long backupsBefore = backupCount();

        assertTrue(loader.reload());

        assertEquals("accepted", loader.active().getString(
                "a4-reload-test.value"));
        assertArrayEquals(expected, Files.readAllBytes(file));
        assertEquals(backupsBefore, backupCount());
    }

    @ParameterizedTest(name = "{0}: malformed startup")
    @MethodSource("cohortSpecs")
    void malformedStartupFailsClosedWithoutWriting(CohortSpec spec)
            throws Exception {
        assertRejectedStartupPreservesBytes(
                spec,
                "root:\n  broken: [one\n");
    }

    @ParameterizedTest(name = "{0}: duplicate-key startup")
    @MethodSource("cohortSpecs")
    void duplicateKeyStartupFailsClosedWithoutWriting(CohortSpec spec)
            throws Exception {
        assertRejectedStartupPreservesBytes(
                spec,
                "root:\n  value: one\n  value: two\n");
    }

    @ParameterizedTest(name = "{0}: malformed reload retains LKG")
    @MethodSource("cohortSpecs")
    void malformedReloadRetainsLastKnownGood(CohortSpec spec)
            throws Exception {
        Path file = configFile(spec);
        OwnerConfigLoader loader = loader(file, spec);
        YamlConfiguration active = loader.loadInitial();
        byte[] invalid = "root: one\nroot: two\n"
                .getBytes(StandardCharsets.UTF_8);
        Files.write(file, invalid);

        assertFalse(loader.reload());

        assertSame(active, loader.active());
        assertArrayEquals(invalid, Files.readAllBytes(file));
    }

    @ParameterizedTest(name = "{0}: backup failure at startup")
    @MethodSource("cohortSpecs")
    void backupFailurePreventsStartupWrite(CohortSpec spec)
            throws Exception {
        Path file = configFile(spec);
        byte[] original = missingSafeOption(spec, bundled(spec.resourceName()));
        Files.write(file, original);
        AtomicInteger writes = new AtomicInteger();
        OwnerConfigLoader loader = loader(
                file,
                spec,
                (source, directory) -> {
                    throw new IOException("forced backup failure");
                },
                (target, contents) -> writes.incrementAndGet());

        assertThrows(IOException.class, loader::loadInitial);

        assertEquals(0, writes.get());
        assertArrayEquals(original, Files.readAllBytes(file));
        assertThrows(IllegalStateException.class, loader::active);
    }

    @ParameterizedTest(name = "{0}: atomic failure at startup")
    @MethodSource("cohortSpecs")
    void atomicFailurePreventsStartupPublication(CohortSpec spec)
            throws Exception {
        Path file = configFile(spec);
        byte[] original = missingSafeOption(spec, bundled(spec.resourceName()));
        Files.write(file, original);
        List<String> operations = new ArrayList<>();
        OwnerConfigLoader loader = loader(
                file,
                spec,
                (source, directory) -> {
                    operations.add("backup");
                    return ConfigBackups.backupRequired(source, directory);
                },
                (target, contents) -> {
                    operations.add("write");
                    throw new IOException("forced atomic failure");
                });

        assertThrows(IOException.class, loader::loadInitial);

        assertEquals(List.of("backup", "write"), operations);
        assertArrayEquals(original, Files.readAllBytes(file));
        assertThrows(IllegalStateException.class, loader::active);
    }

    @ParameterizedTest(name = "{0}: backup failure retains LKG")
    @MethodSource("cohortSpecs")
    void backupFailureOnReloadRetainsLastKnownGood(CohortSpec spec)
            throws Exception {
        Path file = configFile(spec);
        stabilize(file, spec);
        AtomicInteger writes = new AtomicInteger();
        OwnerConfigLoader loader = loader(
                file,
                spec,
                (source, directory) -> {
                    throw new IOException("forced backup failure");
                },
                (target, contents) -> writes.incrementAndGet());
        YamlConfiguration active = loader.loadInitial();
        byte[] rejected = missingSafeOption(spec, Files.readAllBytes(file));
        Files.write(file, rejected);

        assertFalse(loader.reload());

        assertSame(active, loader.active());
        assertEquals(0, writes.get());
        assertArrayEquals(rejected, Files.readAllBytes(file));
    }

    @ParameterizedTest(name = "{0}: atomic failure retains LKG")
    @MethodSource("cohortSpecs")
    void atomicFailureOnReloadRetainsLastKnownGood(CohortSpec spec)
            throws Exception {
        Path file = configFile(spec);
        stabilize(file, spec);
        OwnerConfigLoader loader = loader(
                file,
                spec,
                ConfigBackups::backupRequired,
                (target, contents) -> {
                    throw new IOException("forced atomic failure");
                });
        YamlConfiguration active = loader.loadInitial();
        byte[] rejected = missingSafeOption(spec, Files.readAllBytes(file));
        Files.write(file, rejected);

        assertFalse(loader.reload());

        assertSame(active, loader.active());
        assertArrayEquals(rejected, Files.readAllBytes(file));
    }

    @ParameterizedTest(name = "{0}: no-op and second-load stability")
    @MethodSource("cohortSpecs")
    void noOpAndSecondReloadAreByteStableAndCreateNoBackup(CohortSpec spec)
            throws Exception {
        Path file = configFile(spec);
        OwnerConfigLoader loader = loader(file, spec);
        loader.loadInitial();
        byte[] stable = Files.readAllBytes(file);
        long backupsBefore = backupCount();

        assertTrue(loader.reload());
        assertTrue(loader.reload());

        assertArrayEquals(stable, Files.readAllBytes(file));
        assertEquals(backupsBefore, backupCount());
        assertFalse(loader.lastLoadMutated());
    }

    @ParameterizedTest(name = "{0}: protected owner data")
    @MethodSource("cohortSpecs")
    void customRemovedAndUnknownOwnerDataRemainUntouched(CohortSpec spec)
            throws Exception {
        Path file = configFile(spec);
        stabilize(file, spec);
        YamlConfiguration custom = StrictYamlConfigLoader.load(file).yaml();
        for (String ownerManaged : spec.ownerManagedSections()) {
            removeOneOwnerValue(custom, ownerManaged);
        }
        custom.set("a4-owner-test.unknown", "preserve-me");
        custom.set("a4-owner-test.order", List.of("second", "first"));
        byte[] expected = custom.saveToString()
                .getBytes(StandardCharsets.UTF_8);
        Files.write(file, expected);
        AtomicInteger backups = new AtomicInteger();
        AtomicInteger writes = new AtomicInteger();
        OwnerConfigLoader loader = loader(
                file,
                spec,
                (source, directory) -> {
                    backups.incrementAndGet();
                    return directory.resolve("unused");
                },
                (target, contents) -> writes.incrementAndGet());

        YamlConfiguration active = loader.loadInitial();

        assertEquals("preserve-me", active.getString(
                "a4-owner-test.unknown"));
        assertEquals(List.of("second", "first"), active.getStringList(
                "a4-owner-test.order"));
        assertArrayEquals(expected, Files.readAllBytes(file));
        assertEquals(0, backups.get());
        assertEquals(0, writes.get());
    }

    @ParameterizedTest(name = "{0}: isolated current-runtime fixture")
    @MethodSource("cohortSpecs")
    void isolatedCurrentRuntimeCopyIsValidAndSecondLoadStable(CohortSpec spec)
            throws Exception {
        String fixtureDirectory = System.getenv(
                "SHOTZOK_A4_RUNTIME_FIXTURES");
        Assumptions.assumeTrue(
                fixtureDirectory != null && !fixtureDirectory.isBlank(),
                "No isolated runtime fixture directory supplied.");
        Path fixture = Path.of(fixtureDirectory)
                .resolve(spec.resourceName());
        Assumptions.assumeTrue(
                Files.isRegularFile(fixture, LinkOption.NOFOLLOW_LINKS),
                "Runtime fixture is unavailable: " + fixture);
        Path file = configFile(spec);
        Files.copy(fixture, file);
        OwnerConfigLoader loader = loader(file, spec);

        loader.loadInitial();
        byte[] stable = Files.readAllBytes(file);
        long backupsBefore = backupCount();
        assertTrue(loader.reload());

        assertArrayEquals(stable, Files.readAllBytes(file));
        assertEquals(backupsBefore, backupCount());
    }

    @Test
    void lfAndCrLfNoOpInputsRemainByteIdentical() throws Exception {
        for (String separator : List.of("\n", "\r\n")) {
            Path caseFolder = Files.createDirectory(
                    temporaryFolder.resolve(separator.length() == 1
                            ? "lf"
                            : "crlf"));
            String bundled = "root:\n  enabled: true\n";
            String current = bundled.replace("\n", separator);
            Path file = caseFolder.resolve("fixture.yml");
            byte[] expected = current.getBytes(StandardCharsets.UTF_8);
            Files.write(file, expected);
            AtomicInteger backups = new AtomicInteger();
            AtomicInteger writes = new AtomicInteger();
            OwnerConfigLoader loader = simpleLoader(
                    file,
                    bundled,
                    (source, directory) -> {
                        backups.incrementAndGet();
                        return directory.resolve("unused");
                    },
                    (target, contents) -> writes.incrementAndGet());

            loader.loadInitial();
            assertTrue(loader.reload());

            assertArrayEquals(expected, Files.readAllBytes(file));
            assertEquals(0, backups.get());
            assertEquals(0, writes.get());
        }
    }

    @Test
    void targetedStateUpdatePreservesUntouchedRawTextForLfAndCrLf()
            throws Exception {
        for (String separator : List.of("\n", "\r\n")) {
            Path caseFolder = Files.createDirectory(
                    temporaryFolder.resolve(separator.length() == 1
                            ? "targeted-lf"
                            : "targeted-crlf"));
            String raw = ("# owner heading\n"
                    + "enabled: false\n"
                    + "\n"
                    + "messages:\n"
                    + "  prefix: \"&Owner\" # retain this comment\n"
                    + "  lines:\n"
                    + "    - second\n"
                    + "    - first\n"
                    + "unknown:\n"
                    + "  custom: keep\n").replace("\n", separator);
            Path file = caseFolder.resolve("fixture.yml");
            Files.writeString(file, raw, StandardCharsets.UTF_8);
            AtomicInteger backups = new AtomicInteger();
            AtomicInteger writes = new AtomicInteger();
            OwnerConfigLoader loader = new OwnerConfigLoader(
                    file,
                    caseFolder.resolve("backups"),
                    "fixture.yml",
                    () -> raw.getBytes(StandardCharsets.UTF_8),
                    List.of("messages"),
                    NO_MIGRATION,
                    ignored -> {
                    },
                    (source, directory) -> {
                        backups.incrementAndGet();
                        return ConfigBackups.backupRequired(source, directory);
                    },
                    (target, contents) -> {
                        writes.incrementAndGet();
                        AtomicConfigWriter.write(target, contents);
                    });
            loader.loadInitial();
            String untouched = raw.substring(raw.indexOf("messages:"));

            loader.updateTopLevelSections(
                    List.of("enabled"),
                    candidate -> candidate.set("enabled", true));

            String written = Files.readString(file, StandardCharsets.UTF_8);
            assertTrue(loader.active().getBoolean("enabled"));
            assertTrue(written.endsWith(untouched));
            assertEquals(1, backups.get());
            assertEquals(1, writes.get());
            byte[] stable = Files.readAllBytes(file);

            loader.updateTopLevelSections(
                    List.of("enabled"),
                    candidate -> candidate.set("enabled", true));

            assertArrayEquals(stable, Files.readAllBytes(file));
            assertEquals(1, backups.get());
            assertEquals(1, writes.get());
            assertFalse(loader.lastLoadMutated());
        }
    }

    @Test
    void targetedIndentlessListsRemainValidForLfAndCrLf()
            throws Exception {
        for (String separator : List.of("\n", "\r\n")) {
            Path caseFolder = Files.createDirectory(
                    temporaryFolder.resolve(separator.length() == 1
                            ? "list-lf"
                            : "list-crlf"));
            String raw = ("allowed-players: []\n"
                    + "allowed-player-names: {}\n"
                    + "messages:\n"
                    + "  prefix: \"&Owner\" # retain\n")
                    .replace("\n", separator);
            Path file = caseFolder.resolve("fixture.yml");
            Files.writeString(file, raw, StandardCharsets.UTF_8);
            OwnerConfigLoader loader = new OwnerConfigLoader(
                    file,
                    caseFolder.resolve("backups"),
                    "fixture.yml",
                    () -> raw.getBytes(StandardCharsets.UTF_8),
                    List.of("messages"),
                    NO_MIGRATION,
                    ignored -> {
                    },
                    ConfigBackups::backupRequired,
                    AtomicConfigWriter::write);
            loader.loadInitial();
            String untouched = raw.substring(raw.indexOf("messages:"));
            String uuid = "00000000-0000-0000-0000-000000000001";

            loader.updateTopLevelSections(
                    List.of("allowed-players", "allowed-player-names"),
                    candidate -> {
                        candidate.set("allowed-players", List.of(uuid));
                        candidate.set(
                                "allowed-player-names." + uuid,
                                "FixtureOwner");
                    });

            String written = Files.readString(file, StandardCharsets.UTF_8);
            assertEquals(
                    List.of(uuid),
                    loader.active().getStringList("allowed-players"));
            assertEquals(
                    "FixtureOwner",
                    loader.active().getString(
                            "allowed-player-names." + uuid));
            assertTrue(written.endsWith(untouched));
            assertNotNull(StrictYamlConfigLoader.load(file));
        }
    }

    @Test
    void targetedStateBackupFailureRetainsBytesAndActiveSnapshot()
            throws Exception {
        Path file = temporaryFolder.resolve("fixture.yml");
        byte[] original = "enabled: false\nmessages:\n  prefix: owner\n"
                .getBytes(StandardCharsets.UTF_8);
        Files.write(file, original);
        AtomicInteger writes = new AtomicInteger();
        OwnerConfigLoader loader = new OwnerConfigLoader(
                file,
                backupDirectory(),
                "fixture.yml",
                () -> original,
                List.of("messages"),
                NO_MIGRATION,
                ignored -> {
                },
                (source, directory) -> {
                    throw new IOException("forced targeted backup failure");
                },
                (target, contents) -> writes.incrementAndGet());
        YamlConfiguration active = loader.loadInitial();

        assertThrows(
                IOException.class,
                () -> loader.updateTopLevelSections(
                        List.of("enabled"),
                        candidate -> candidate.set("enabled", true)));

        assertSame(active, loader.active());
        assertFalse(loader.active().getBoolean("enabled"));
        assertArrayEquals(original, Files.readAllBytes(file));
        assertEquals(0, writes.get());
    }

    @Test
    void targetedStateAtomicFailureRollsBackAndRetainsActiveSnapshot()
            throws Exception {
        Path file = temporaryFolder.resolve("fixture.yml");
        byte[] original = "enabled: false\nmessages:\n  prefix: owner\n"
                .getBytes(StandardCharsets.UTF_8);
        Files.write(file, original);
        OwnerConfigLoader loader = new OwnerConfigLoader(
                file,
                backupDirectory(),
                "fixture.yml",
                () -> original,
                List.of("messages"),
                NO_MIGRATION,
                ignored -> {
                },
                ConfigBackups::backupRequired,
                (target, contents) -> {
                    Files.writeString(
                            target,
                            "corrupt: [\n",
                            StandardCharsets.UTF_8);
                    throw new IOException("forced targeted write failure");
                });
        YamlConfiguration active = loader.loadInitial();

        assertThrows(
                IOException.class,
                () -> loader.updateTopLevelSections(
                        List.of("enabled"),
                        candidate -> candidate.set("enabled", true)));

        assertSame(active, loader.active());
        assertFalse(loader.active().getBoolean("enabled"));
        assertArrayEquals(original, Files.readAllBytes(file));
    }

    @Test
    void targetedStateMutationCannotChangeAnUndeclaredSection()
            throws Exception {
        Path file = temporaryFolder.resolve("fixture.yml");
        byte[] original = "enabled: false\nmessages:\n  prefix: owner\n"
                .getBytes(StandardCharsets.UTF_8);
        Files.write(file, original);
        AtomicInteger backups = new AtomicInteger();
        AtomicInteger writes = new AtomicInteger();
        OwnerConfigLoader loader = new OwnerConfigLoader(
                file,
                backupDirectory(),
                "fixture.yml",
                () -> original,
                List.of("messages"),
                NO_MIGRATION,
                ignored -> {
                },
                (source, directory) -> {
                    backups.incrementAndGet();
                    return directory.resolve("unused");
                },
                (target, contents) -> writes.incrementAndGet());
        YamlConfiguration active = loader.loadInitial();

        assertThrows(
                IOException.class,
                () -> loader.updateTopLevelSections(
                        List.of("enabled"),
                        candidate -> {
                            candidate.set("enabled", true);
                            candidate.set("messages.prefix", "changed");
                        }));

        assertSame(active, loader.active());
        assertArrayEquals(original, Files.readAllBytes(file));
        assertEquals(0, backups.get());
        assertEquals(0, writes.get());
    }

    @ParameterizedTest(name = "{0}: targeted command state")
    @MethodSource("directStateSpecs")
    void scopedCommandStateUpdatesDoNotRewriteOwnerFacingSections(
            DirectStateSpec spec
    ) throws Exception {
        Path file = temporaryFolder.resolve(spec.profile().resourceName());
        byte[] bundled = bundled(spec.profile().resourceName());
        Files.write(file, bundled);
        AtomicInteger backups = new AtomicInteger();
        AtomicInteger writes = new AtomicInteger();
        OwnerConfigLoader loader = new OwnerConfigLoader(
                file,
                backupDirectory(),
                spec.profile().resourceName(),
                () -> bundled,
                spec.profile().ownerManagedSections(),
                NO_MIGRATION,
                ignored -> {
                },
                (source, directory) -> {
                    backups.incrementAndGet();
                    return ConfigBackups.backupRequired(source, directory);
                },
                (target, contents) -> {
                    writes.incrementAndGet();
                    AtomicConfigWriter.write(target, contents);
                });
        loader.loadInitial();
        List<String> untouchedOwnerSections = spec.profile()
                .ownerManagedSections()
                .stream()
                .filter(path -> spec.sections().stream().noneMatch(
                        section -> path.equals(section)
                                || path.startsWith(section + ".")))
                .toList();
        Map<String, Object> ownerBefore = ownerValues(
                loader.active(),
                untouchedOwnerSections);

        loader.updateTopLevelSections(spec.sections(), spec.mutation());

        assertEquals(
                ownerBefore,
                ownerValues(
                        loader.active(),
                        untouchedOwnerSections));
        assertEquals(1, backups.get());
        assertEquals(1, writes.get());
        assertNotNull(StrictYamlConfigLoader.load(file));
    }

    @ParameterizedTest(name = "{0}: separate state isolation")
    @MethodSource("separateStateSpecs")
    void ownerConfigLifecycleNeverTouchesSeparateRuntimeState(
            SeparateStateSpec spec
    ) throws Exception {
        byte[] bundled = bundled(spec.profile().resourceName());
        YamlConfiguration current = StrictYamlConfigLoader.parse(
                "fixture " + spec.profile().resourceName(),
                new String(bundled, StandardCharsets.UTF_8)).yaml();
        current.set(spec.safeOption(), null);
        Path config = temporaryFolder.resolve(spec.profile().resourceName());
        Files.writeString(
                config,
                current.saveToString(),
                StandardCharsets.UTF_8);
        Path separateState = temporaryFolder.resolve(spec.relativeState());
        Files.createDirectories(separateState.getParent());
        byte[] sentinel = ("private-state:\r\n"
                + "  owner: unchanged\r\n")
                .getBytes(StandardCharsets.UTF_8);
        Files.write(separateState, sentinel);
        OwnerConfigLoader loader = new OwnerConfigLoader(
                config,
                backupDirectory(),
                spec.profile().resourceName(),
                () -> bundled,
                spec.profile().ownerManagedSections(),
                NO_MIGRATION,
                ignored -> {
                },
                ConfigBackups::backupRequired,
                AtomicConfigWriter::write);

        loader.loadInitial();
        assertTrue(loader.reload());

        assertArrayEquals(sentinel, Files.readAllBytes(separateState));
    }

    @Test
    void successfulMutationRequiresBackupBeforeAtomicWriteAndThenStabilizes()
            throws Exception {
        Path file = temporaryFolder.resolve("fixture.yml");
        byte[] original = "root:\n  kept: owner\n"
                .getBytes(StandardCharsets.UTF_8);
        Files.write(file, original);
        List<String> operations = new ArrayList<>();
        OwnerConfigLoader loader = simpleLoader(
                file,
                "root:\n  kept: default\n  added: safe\n",
                (source, directory) -> {
                    operations.add("backup");
                    return ConfigBackups.backupRequired(source, directory);
                },
                (target, contents) -> {
                    operations.add("write");
                    AtomicConfigWriter.write(target, contents);
                });

        YamlConfiguration active = loader.loadInitial();

        assertEquals("owner", active.getString("root.kept"));
        assertEquals("safe", active.getString("root.added"));
        assertEquals(List.of("backup", "write"), operations);
        Path backup = onlyBackup();
        assertArrayEquals(original, Files.readAllBytes(backup));
        byte[] stable = Files.readAllBytes(file);

        assertTrue(loader.reload());
        assertArrayEquals(stable, Files.readAllBytes(file));
        assertEquals(List.of("backup", "write"), operations);
    }

    @Test
    void semanticValidationFailurePreventsBackupWriteAndPublication()
            throws Exception {
        Path file = temporaryFolder.resolve("fixture.yml");
        byte[] original = "root:\n  kept: owner\n"
                .getBytes(StandardCharsets.UTF_8);
        Files.write(file, original);
        AtomicInteger backups = new AtomicInteger();
        AtomicInteger writes = new AtomicInteger();
        OwnerConfigLoader loader = simpleLoader(
                file,
                "root:\n  kept: default\n  added: safe\n",
                (source, directory) -> {
                    backups.incrementAndGet();
                    return directory.resolve("unused");
                },
                (target, contents) -> writes.incrementAndGet());

        assertThrows(
                IOException.class,
                () -> loader.loadInitialValidated(candidate -> {
                    throw new IOException("forced semantic rejection");
                }));

        assertEquals(0, backups.get());
        assertEquals(0, writes.get());
        assertArrayEquals(original, Files.readAllBytes(file));
        assertThrows(IllegalStateException.class, loader::active);
    }

    @Test
    void semanticReloadFailureRetainsTypedAndYamlLastKnownGood()
            throws Exception {
        Path file = temporaryFolder.resolve("fixture.yml");
        Files.writeString(file, "value: accepted\n", StandardCharsets.UTF_8);
        OwnerConfigLoader loader = simpleLoader(
                file,
                "value: accepted\n",
                ConfigBackups::backupRequired,
                AtomicConfigWriter::write);
        String active = loader.loadInitialValidated(
                yaml -> yaml.getString("value"));
        YamlConfiguration yamlActive = loader.active();
        byte[] rejected = "value: rejected\n"
                .getBytes(StandardCharsets.UTF_8);
        Files.write(file, rejected);

        OwnerConfigLoader.ReloadResult<String> result =
                loader.reloadValidated(yaml -> {
                    if (!"accepted".equals(yaml.getString("value"))) {
                        throw new IOException("rejected value");
                    }
                    return yaml.getString("value");
                });

        assertFalse(result.accepted());
        assertEquals("accepted", active);
        assertSame(yamlActive, loader.active());
        assertArrayEquals(rejected, Files.readAllBytes(file));
    }

    @Test
    void repeatedValidatedLoadNeverTreatsADeletedConfigAsFirstInstall()
            throws Exception {
        Path file = temporaryFolder.resolve("fixture.yml");
        byte[] original = "value: owner\n".getBytes(StandardCharsets.UTF_8);
        Files.write(file, original);
        OwnerConfigLoader loader = simpleLoader(
                file,
                "value: bundled\n",
                ConfigBackups::backupRequired,
                AtomicConfigWriter::write);
        YamlConfiguration active = loader.loadInitial();
        Files.delete(file);

        assertThrows(IOException.class, loader::loadInitial);

        assertSame(active, loader.active());
        assertFalse(Files.exists(file));
    }

    @Test
    void targetedSemanticFailureCausesNoBackupWriteOrPublication()
            throws Exception {
        Path file = temporaryFolder.resolve("fixture.yml");
        byte[] original = "state:\n  enabled: false\nowner: keep\n"
                .getBytes(StandardCharsets.UTF_8);
        Files.write(file, original);
        AtomicInteger backups = new AtomicInteger();
        AtomicInteger writes = new AtomicInteger();
        OwnerConfigLoader loader = new OwnerConfigLoader(
                file,
                backupDirectory(),
                "fixture.yml",
                () -> original,
                List.of("owner"),
                NO_MIGRATION,
                ignored -> {
                },
                (source, directory) -> {
                    backups.incrementAndGet();
                    return directory.resolve("unused");
                },
                (target, contents) -> writes.incrementAndGet());
        YamlConfiguration active = loader.loadInitial();

        assertThrows(
                IOException.class,
                () -> loader.updateTopLevelSectionsValidated(
                        List.of("state"),
                        candidate -> candidate.set("state.enabled", true),
                        candidate -> {
                            throw new IOException("forced semantic rejection");
                        }));

        assertSame(active, loader.active());
        assertArrayEquals(original, Files.readAllBytes(file));
        assertEquals(0, backups.get());
        assertEquals(0, writes.get());
    }

    @Test
    void writeThatCorruptsThenFailsIsRolledBackToOriginalBytes()
            throws Exception {
        Path file = temporaryFolder.resolve("fixture.yml");
        byte[] original = "root:\n  kept: owner\n"
                .getBytes(StandardCharsets.UTF_8);
        Files.write(file, original);
        OwnerConfigLoader loader = simpleLoader(
                file,
                "root:\n  kept: default\n  added: safe\n",
                ConfigBackups::backupRequired,
                (target, contents) -> {
                    Files.writeString(target, "corrupt: [\n");
                    throw new IOException("forced post-write failure");
                });

        assertThrows(IOException.class, loader::loadInitial);

        assertArrayEquals(original, Files.readAllBytes(file));
        assertThrows(IllegalStateException.class, loader::active);
    }

    @Test
    void protectedAncestorsAndDescendantsAreNeverRestored()
            throws Exception {
        Path file = temporaryFolder.resolve("fixture.yml");
        byte[] owner = "other: owner\n".getBytes(StandardCharsets.UTF_8);
        Files.write(file, owner);
        OwnerConfigLoader loader = new OwnerConfigLoader(
                file,
                temporaryFolder.resolve("backups"),
                "fixture.yml",
                () -> ("root:\n"
                        + "  managed:\n"
                        + "    child:\n"
                        + "      value: default\n"
                        + "  safe-sibling: true\n")
                        .getBytes(StandardCharsets.UTF_8),
                List.of("root.managed.child"),
                NO_MIGRATION,
                ignored -> {
                },
                ConfigBackups::backupRequired,
                AtomicConfigWriter::write);

        YamlConfiguration active = loader.loadInitial();

        assertFalse(active.contains("root"));
        assertArrayEquals(owner, Files.readAllBytes(file));
        assertFalse(Files.exists(temporaryFolder.resolve("backups")));
    }

    @Test
    void directoryTargetIsRejectedWithoutRewrite() throws Exception {
        Path directory = Files.createDirectory(
                temporaryFolder.resolve("directory.yml"));
        OwnerConfigLoader directoryLoader = simpleLoader(
                directory,
                "root: default\n",
                ConfigBackups::backupRequired,
                AtomicConfigWriter::write);
        assertThrows(IOException.class, directoryLoader::loadInitial);
    }

    @Test
    void symlinkTargetIsRejectedWithoutRewriteWhenPlatformSupportsIt()
            throws Exception {
        Path target = temporaryFolder.resolve("target.yml");
        byte[] original = "root: owner\n".getBytes(StandardCharsets.UTF_8);
        Files.write(target, original);
        Path link = temporaryFolder.resolve("link.yml");
        try {
            Files.createSymbolicLink(link, target.getFileName());
        } catch (IOException | UnsupportedOperationException exception) {
            Assumptions.abort("File symlinks are unavailable: "
                    + exception.getMessage());
        }
        OwnerConfigLoader linkLoader = simpleLoader(
                link,
                "root: default\n",
                ConfigBackups::backupRequired,
                AtomicConfigWriter::write);

        assertThrows(IOException.class, linkLoader::loadInitial);
        assertArrayEquals(original, Files.readAllBytes(target));
        assertTrue(Files.isSymbolicLink(link));
    }

    @Test
    void aliasedAndInvalidUtf8TargetsAreRejectedWithoutRewrite()
            throws Exception {
        for (byte[] invalid : List.of(
                ("base: &base\n"
                        + "  enabled: true\n"
                        + "copy: *base\n").getBytes(StandardCharsets.UTF_8),
                new byte[]{'r', 'o', 'o', 't', ':', ' ', (byte) 0xC3, 0x28})) {
            Path caseFolder = Files.createTempDirectory(
                    temporaryFolder,
                    "unsafe-");
            Path file = caseFolder.resolve("fixture.yml");
            Files.write(file, invalid);
            OwnerConfigLoader loader = new OwnerConfigLoader(
                    file,
                    caseFolder.resolve("backups"),
                    "fixture.yml",
                    () -> "root: default\n".getBytes(StandardCharsets.UTF_8),
                    List.of(),
                    NO_MIGRATION,
                    ignored -> {
                    },
                    ConfigBackups::backupRequired,
                    AtomicConfigWriter::write);

            assertThrows(IOException.class, loader::loadInitial);
            assertArrayEquals(invalid, Files.readAllBytes(file));
            assertFalse(Files.exists(caseFolder.resolve("backups")));
        }
    }

    @Test
    void missingSafeSectionIsCopiedAsAValidatedYamlMapping()
            throws Exception {
        Path file = temporaryFolder.resolve("fixture.yml");
        Files.writeString(file, "owner: keep\n", StandardCharsets.UTF_8);
        OwnerConfigLoader loader = simpleLoader(
                file,
                "owner: default\nfeature:\n  enabled: true\n",
                ConfigBackups::backupRequired,
                AtomicConfigWriter::write);

        YamlConfiguration active = loader.loadInitial();

        assertEquals("keep", active.getString("owner"));
        assertTrue(active.getBoolean("feature.enabled"));
        assertNotNull(StrictYamlConfigLoader.load(file));
    }

    @Test
    void malformedLegacySourceNeverCreatesOrReplacesFirstInstallTarget()
            throws Exception {
        Path file = temporaryFolder.resolve("fixture.yml");
        Path legacy = temporaryFolder.resolve("legacy.yml");
        byte[] invalid = "root:\n  broken: [one\n"
                .getBytes(StandardCharsets.UTF_8);
        Files.write(legacy, invalid);
        OwnerConfigLoader loader = simpleLoader(
                file,
                "root: default\n",
                ConfigBackups::backupRequired,
                AtomicConfigWriter::write);

        assertThrows(IOException.class, () -> loader.loadInitial(legacy));

        assertFalse(Files.exists(file, LinkOption.NOFOLLOW_LINKS));
        assertArrayEquals(invalid, Files.readAllBytes(legacy));
    }

    @Test
    void validCrLfLegacySourceCreatesAnExactFirstInstallCopy()
            throws Exception {
        Path file = temporaryFolder.resolve("fixture.yml");
        Path legacy = temporaryFolder.resolve("legacy.yml");
        byte[] owner = "root:\r\n  value: owner\r\n"
                .getBytes(StandardCharsets.UTF_8);
        Files.write(legacy, owner);
        OwnerConfigLoader loader = simpleLoader(
                file,
                "root:\n  value: default\n",
                ConfigBackups::backupRequired,
                AtomicConfigWriter::write);

        YamlConfiguration active = loader.loadInitial(legacy);

        assertEquals("owner", active.getString("root.value"));
        assertArrayEquals(owner, Files.readAllBytes(file));
        assertFalse(Files.exists(backupDirectory()));
    }

    private void assertRejectedStartupPreservesBytes(
            CohortSpec spec,
            String invalid
    ) throws Exception {
        Path file = configFile(spec);
        byte[] before = invalid.getBytes(StandardCharsets.UTF_8);
        Files.write(file, before);
        AtomicInteger backups = new AtomicInteger();
        AtomicInteger writes = new AtomicInteger();
        OwnerConfigLoader loader = loader(
                file,
                spec,
                (source, directory) -> {
                    backups.incrementAndGet();
                    return directory.resolve("unused");
                },
                (target, contents) -> writes.incrementAndGet());

        assertThrows(IOException.class, loader::loadInitial);

        assertArrayEquals(before, Files.readAllBytes(file));
        assertEquals(0, backups.get());
        assertEquals(0, writes.get());
        assertFalse(Files.exists(backupDirectory()));
    }

    private Path configFile(CohortSpec spec) {
        return temporaryFolder.resolve(spec.resourceName());
    }

    private OwnerConfigLoader loader(Path file, CohortSpec spec) {
        return loader(
                file,
                spec,
                ConfigBackups::backupRequired,
                AtomicConfigWriter::write);
    }

    private OwnerConfigLoader loader(
            Path file,
            CohortSpec spec,
            OwnerConfigLoader.BackupOperation backupOperation,
            OwnerConfigLoader.WriteOperation writeOperation
    ) {
        return new OwnerConfigLoader(
                file,
                backupDirectory(),
                spec.resourceName(),
                () -> bundledFor(spec),
                spec.ownerManagedSections(),
                spec.migration(),
                ignored -> {
                },
                backupOperation,
                writeOperation);
    }

    private OwnerConfigLoader simpleLoader(
            Path file,
            String bundled,
            OwnerConfigLoader.BackupOperation backupOperation,
            OwnerConfigLoader.WriteOperation writeOperation
    ) {
        return new OwnerConfigLoader(
                file,
                backupDirectory(),
                "fixture.yml",
                () -> bundled.getBytes(StandardCharsets.UTF_8),
                List.of(),
                NO_MIGRATION,
                ignored -> {
                },
                backupOperation,
                writeOperation);
    }

    private void stabilize(Path file, CohortSpec spec) throws Exception {
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            Files.write(file, bundled(spec.resourceName()));
        }
        loader(file, spec).loadInitial();
    }

    private byte[] missingSafeOption(CohortSpec spec, byte[] source)
            throws Exception {
        YamlConfiguration yaml = StrictYamlConfigLoader.parse(
                "fixture " + spec.resourceName(),
                new String(source, StandardCharsets.UTF_8)).yaml();
        yaml.set(spec.safeOption(), null);
        return yaml.saveToString().getBytes(StandardCharsets.UTF_8);
    }

    private static void removeOneOwnerValue(
            YamlConfiguration yaml,
            String path
    ) {
        ConfigurationSection section = yaml.getConfigurationSection(path);
        if (section != null && !section.getKeys(false).isEmpty()) {
            String key = section.getKeys(false).iterator().next();
            yaml.set(path + "." + key, null);
            return;
        }
        List<?> values = yaml.getList(path);
        if (values != null) {
            List<Object> custom = new ArrayList<>(values);
            if (!custom.isEmpty()) {
                custom.removeFirst();
            }
            Collections.reverse(custom);
            yaml.set(path, custom);
            return;
        }
        yaml.set(path, null);
    }

    private static Map<String, Object> ownerValues(
            YamlConfiguration yaml,
            Collection<String> ownerManagedSections
    ) {
        Map<String, Object> values = new LinkedHashMap<>();
        for (String path : ownerManagedSections) {
            ConfigurationSection section = yaml.getConfigurationSection(path);
            if (section != null) {
                for (String child : section.getKeys(true)) {
                    if (!section.isConfigurationSection(child)) {
                        values.put(path + "." + child, section.get(child));
                    }
                }
                continue;
            }
            values.put(path, yaml.get(path));
        }
        return values;
    }

    private byte[] bundled(String resourceName) throws IOException {
        try (InputStream input = OwnerConfigLoaderTest.class
                .getResourceAsStream("/" + resourceName)) {
            if (input == null) {
                throw new IOException(
                        "Missing test resource: " + resourceName);
            }
            return input.readAllBytes();
        }
    }

    private byte[] bundledFor(CohortSpec spec) throws IOException {
        byte[] source = bundled(spec.resourceName());
        YamlConfiguration yaml = StrictYamlConfigLoader.parse(
                "bundled test " + spec.resourceName(),
                new String(source, StandardCharsets.UTF_8)).yaml();
        if (!yaml.contains(spec.safeOption())) {
            yaml.set(spec.safeOption(), true);
            return yaml.saveToString().getBytes(StandardCharsets.UTF_8);
        }
        return source;
    }

    private Path backupDirectory() {
        return temporaryFolder.resolve("backups");
    }

    private long backupCount() throws IOException {
        if (!Files.exists(backupDirectory(), LinkOption.NOFOLLOW_LINKS)) {
            return 0L;
        }
        try (Stream<Path> paths = Files.list(backupDirectory())) {
            return paths.filter(path -> Files.isRegularFile(
                    path,
                    LinkOption.NOFOLLOW_LINKS)).count();
        }
    }

    private Path onlyBackup() throws IOException {
        try (Stream<Path> paths = Files.list(backupDirectory())) {
            List<Path> backups = paths.filter(path -> Files.isRegularFile(
                    path,
                    LinkOption.NOFOLLOW_LINKS)).toList();
            assertEquals(1, backups.size());
            return backups.getFirst();
        }
    }

    private static Stream<CohortSpec> cohortSpecs() {
        return Stream.of(
                new CohortSpec(
                        OwnerConfigProfile.BROADCAST,
                        "audit.enabled",
                        NO_MIGRATION),
                new CohortSpec(
                        OwnerConfigProfile.RULES,
                        "gui.wrap-lore",
                        NO_MIGRATION),
                new CohortSpec(
                        OwnerConfigProfile.LINKS,
                        "messages.reloaded",
                        NO_MIGRATION),
                new CohortSpec(
                        OwnerConfigProfile.GUIDE,
                        "first-join.enabled",
                        ShotzokGuidePlugin::migrateGuideConfig),
                new CohortSpec(
                        OwnerConfigProfile.PROFILE,
                        "keys.currency",
                        (current, defaults) ->
                                ShotzokProfilePlugin.applyPhase8ProfileMigration(
                                        current,
                                        defaults,
                                        ignored -> {
                                        })),
                new CohortSpec(
                        OwnerConfigProfile.KILL_REWARDS,
                        "enabled",
                        NO_MIGRATION),
                new CohortSpec(
                        OwnerConfigProfile.HOMES,
                        "locked-homes.enabled",
                        NO_MIGRATION),
                new CohortSpec(
                        OwnerConfigProfile.REPORTS,
                        "cooldown-seconds",
                        NO_MIGRATION),
                new CohortSpec(
                        OwnerConfigProfile.MOD_PANEL,
                        "logging.enabled",
                        NO_MIGRATION),
                new CohortSpec(
                        OwnerConfigProfile.ADMIN_PANEL,
                        "audit.enabled",
                        NO_MIGRATION),
                new CohortSpec(
                        OwnerConfigProfile.VANISH,
                        "mob-spawning.disable-while-vanished",
                        NO_MIGRATION),
                new CohortSpec(
                        OwnerConfigProfile.EVENTS,
                        "limits.maximum-name-length",
                        NO_MIGRATION),
                new CohortSpec(
                        OwnerConfigProfile.TPA,
                        "enabled",
                        NO_MIGRATION),
                new CohortSpec(
                        OwnerConfigProfile.DOUBLE_JUMP,
                        "cooldown-millis",
                        NO_MIGRATION),
                new CohortSpec(
                        OwnerConfigProfile.MAINTENANCE,
                        "motd.enabled",
                        NO_MIGRATION),
                new CohortSpec(
                        OwnerConfigProfile.SPAWN,
                        "first-join-spawn.enabled",
                        NO_MIGRATION),
                new CohortSpec(
                        OwnerConfigProfile.RANKS,
                        "menu.size",
                        NO_MIGRATION),
                new CohortSpec(
                        OwnerConfigProfile.BOUNTIES,
                        "config-version",
                        NO_MIGRATION),
                new CohortSpec(
                        OwnerConfigProfile.CHALLENGES,
                        "schema-version",
                        NO_MIGRATION),
                new CohortSpec(
                        OwnerConfigProfile.RTP,
                        "config-version",
                        NO_MIGRATION),
                new CohortSpec(
                        OwnerConfigProfile.AUCTION,
                        "config-version",
                        NO_MIGRATION),
                new CohortSpec(
                        OwnerConfigProfile.ECONOMY_OPERATIONS,
                        "config-migrations.admin-help",
                        NO_MIGRATION),
                new CohortSpec(
                        OwnerConfigProfile.WORTH,
                        "config-version",
                        NO_MIGRATION),
                new CohortSpec(
                        OwnerConfigProfile.FREE_KEYS,
                        "a4-test-safe.enabled",
                        NO_MIGRATION),
                new CohortSpec(
                        OwnerConfigProfile.KEYSHOP,
                        "a4-test-safe.enabled",
                        NO_MIGRATION),
                new CohortSpec(
                        OwnerConfigProfile.AFK_REWARDS,
                        "a4-test-safe.enabled",
                        NO_MIGRATION),
                new CohortSpec(
                        OwnerConfigProfile.UPDATE_BOOK,
                        "delay-ticks",
                        NO_MIGRATION),
                new CohortSpec(
                        OwnerConfigProfile.ANALYTICS,
                        "reports.catch-up-hours",
                        NO_MIGRATION));
    }

    private static Stream<DirectStateSpec> directStateSpecs() {
        return Stream.of(
                new DirectStateSpec(
                        OwnerConfigProfile.DOUBLE_JUMP,
                        List.of("regions"),
                        candidate -> {
                            candidate.set("regions.fixture.enabled", true);
                            candidate.set("regions.fixture.world", "world");
                        }),
                new DirectStateSpec(
                        OwnerConfigProfile.MAINTENANCE,
                        List.of("enabled"),
                        candidate -> candidate.set("enabled", true)),
                new DirectStateSpec(
                        OwnerConfigProfile.MAINTENANCE,
                        List.of(
                                "allowed-players",
                                "allowed-player-names"),
                        candidate -> {
                            String uuid =
                                    "00000000-0000-0000-0000-000000000001";
                            candidate.set("allowed-players", List.of(uuid));
                            candidate.set(
                                    "allowed-player-names." + uuid,
                                    "FixtureOwner");
                        }),
                new DirectStateSpec(
                        OwnerConfigProfile.SPAWN,
                        List.of("spawn"),
                        candidate -> {
                            candidate.set("spawn.world", "fixture-world");
                            candidate.set("spawn.x", 12.5D);
                            candidate.set("spawn.y", 80.0D);
                            candidate.set("spawn.z", -4.25D);
                            candidate.set("spawn.yaw", 90.0D);
                            candidate.set("spawn.pitch", 5.0D);
                        }),
                new DirectStateSpec(
                        OwnerConfigProfile.RTP,
                        List.of("portals"),
                        candidate -> {
                            candidate.set("portals.fixture.enabled", true);
                            candidate.set(
                                    "portals.fixture.source-world",
                                    "fixture-world");
                        }),
                new DirectStateSpec(
                        OwnerConfigProfile.CHALLENGES,
                        List.of("definitions"),
                        candidate -> candidate.set(
                                "definitions.farming.wheat.enabled",
                                false)),
                new DirectStateSpec(
                        OwnerConfigProfile.AFK_REWARDS,
                        List.of("areas"),
                        candidate -> {
                            candidate.set("areas.fixture.enabled", true);
                            candidate.set("areas.fixture.world", "world");
                            candidate.set("areas.fixture.min.x", 1);
                            candidate.set("areas.fixture.min.y", 2);
                            candidate.set("areas.fixture.min.z", 3);
                            candidate.set("areas.fixture.max.x", 4);
                            candidate.set("areas.fixture.max.y", 5);
                            candidate.set("areas.fixture.max.z", 6);
                        }));
    }

    private static Stream<SeparateStateSpec> separateStateSpecs() {
        return Stream.of(
                new SeparateStateSpec(
                        OwnerConfigProfile.ADMIN_PANEL,
                        "audit.enabled",
                        Path.of("data", "private", "admin-auth.yml")),
                new SeparateStateSpec(
                        OwnerConfigProfile.VANISH,
                        "mob-spawning.disable-while-vanished",
                        Path.of("data", "vanish.yml")),
                new SeparateStateSpec(
                        OwnerConfigProfile.EVENTS,
                        "limits.maximum-name-length",
                        Path.of("data", "events", "runtime.yml")),
                new SeparateStateSpec(
                        OwnerConfigProfile.CHALLENGES,
                        "database.busy-timeout-millis",
                        Path.of("data", "challenges", "challenges.db")),
                new SeparateStateSpec(
                        OwnerConfigProfile.RTP,
                        "config-version",
                        Path.of("data", "rtp", "cooldowns.db")),
                new SeparateStateSpec(
                        OwnerConfigProfile.AUCTION,
                        "config-version",
                        Path.of("data", "economy", "economy.db")),
                new SeparateStateSpec(
                        OwnerConfigProfile.FREE_KEYS,
                        "a4-test-safe.enabled",
                        Path.of("data", "free-keys.yml")),
                new SeparateStateSpec(
                        OwnerConfigProfile.KEYSHOP,
                        "a4-test-safe.enabled",
                        Path.of("data", "private", "keyshop-provenance.yml")),
                new SeparateStateSpec(
                        OwnerConfigProfile.AFK_REWARDS,
                        "a4-test-safe.enabled",
                        Path.of("data", "alt-groups.yml")));
    }

    private record CohortSpec(
            OwnerConfigProfile profile,
            String safeOption,
            OwnerConfigLoader.ConfigMigration migration
    ) {
        private String resourceName() {
            return profile.resourceName();
        }

        private List<String> ownerManagedSections() {
            return profile.ownerManagedSections();
        }

        @Override
        public String toString() {
            return resourceName();
        }
    }

    private record DirectStateSpec(
            OwnerConfigProfile profile,
            List<String> sections,
            OwnerConfigLoader.ConfigMutation mutation
    ) {
        @Override
        public String toString() {
            return profile.resourceName();
        }
    }


    private record SeparateStateSpec(
            OwnerConfigProfile profile,
            String safeOption,
            Path relativeState
    ) {
        @Override
        public String toString() {
            return profile.resourceName();
        }
    }
}
