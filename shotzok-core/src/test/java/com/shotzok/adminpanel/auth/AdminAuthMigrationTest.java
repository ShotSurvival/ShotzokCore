package com.shotzok.adminpanel.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.core.AtomicConfigWriter;
import com.shotzok.core.ConfigBackups;
import com.shotzok.core.StrictYamlConfigLoader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class AdminAuthMigrationTest {
    @TempDir
    Path temporaryFolder;

    private final AdminAuthYamlCodec codec = new AdminAuthYamlCodec();

    @Test
    void validLegacySourceMigratesToMissingDestinationAndSecondRunIsStable()
            throws Exception {
        Fixture fixture = fixture(AdminAuthTestFixtures.legacyYaml("\n"));
        var beforeYaml = StrictYamlConfigLoader.load(fixture.legacy()).yaml();
        TestIo io = new TestIo();

        AdminAuthMigration.BootstrapResult result = bootstrap(fixture, io);

        assertFalse(result.cleanupPending());
        assertTrue(result.legacyConfigValid());
        assertTrue(result.store().isAuthorized(
                AdminAuthTestFixtures.STAFF_ID,
                AdminAuthTestFixtures.STAFF_NAME));
        assertTrue(result.store().verifyCredential(
                AdminAuthTestFixtures.STAFF_ID,
                AdminAuthTestFixtures.STAFF_NAME,
                AdminAuthTestFixtures.ORIGINAL_KEY));
        assertNoLegacyPaths(fixture.legacy());
        var afterYaml = StrictYamlConfigLoader.load(fixture.legacy()).yaml();
        assertEquals(
                AdminAuthTestFixtures.unrelatedLeaves(beforeYaml),
                AdminAuthTestFixtures.unrelatedLeaves(afterYaml));
        assertTrue(Files.isRegularFile(fixture.destination()));
        assertEquals(AdminAuthState.MigrationState.Status.COMPLETE,
                codec.load(fixture.destination()).migration().status());
        assertTrue(io.securedDirectories.stream().anyMatch(path ->
                path.endsWith("admin-auth-migration")));
        assertTrue(io.securedFiles.size() >= 2);

        String sourceHash = hash(fixture.legacy());
        String destinationHash = hash(fixture.destination());
        bootstrap(fixture, new TestIo());
        assertEquals(sourceHash, hash(fixture.legacy()));
        assertEquals(destinationHash, hash(fixture.destination()));
    }

    @Test
    void noLegacyAuthCreatesEmptyPrivateStoreWithoutRewritingUi()
            throws Exception {
        String uiOnly = "security:\n  enabled: true\nui:\n  title: Owner\n";
        Fixture fixture = fixture(uiOnly);
        String before = hash(fixture.legacy());

        AdminAuthMigration.BootstrapResult result = bootstrap(
                fixture, new TestIo());

        assertFalse(result.cleanupPending());
        assertEquals(before, hash(fixture.legacy()));
        assertTrue(codec.load(fixture.destination()).credentials().isEmpty());
        assertTrue(codec.load(fixture.destination())
                .authorizedUuids().isEmpty());
    }

    @Test
    void validDestinationWithoutLegacyStateIsNotRewritten()
            throws Exception {
        Fixture fixture = fixture(
                "security:\n  enabled: true\nui:\n  title: Owner\n");
        writeDestination(fixture, AdminAuthTestFixtures.credentialState(false));
        String before = hash(fixture.destination());

        AdminAuthMigration.BootstrapResult result = bootstrap(
                fixture, new TestIo());

        assertFalse(result.cleanupPending());
        assertEquals(before, hash(fixture.destination()));
        assertTrue(result.store().verifyCredential(
                AdminAuthTestFixtures.STAFF_ID,
                AdminAuthTestFixtures.STAFF_NAME,
                AdminAuthTestFixtures.ORIGINAL_KEY));
    }

    @Test
    void identicalExistingDestinationCleansLegacyWithoutOverwritingAuthority()
            throws Exception {
        Fixture fixture = fixture(AdminAuthTestFixtures.legacyYaml("\n"));
        AdminAuthState imported = LegacyAdminAuthSnapshot
                .load(fixture.legacy()).state();
        writeDestination(fixture, imported);

        AdminAuthMigration.BootstrapResult result = bootstrap(
                fixture, new TestIo());

        assertFalse(result.cleanupPending());
        assertNoLegacyPaths(fixture.legacy());
        assertTrue(result.store().verifyCredential(
                AdminAuthTestFixtures.STAFF_ID,
                AdminAuthTestFixtures.STAFF_NAME,
                AdminAuthTestFixtures.ORIGINAL_KEY));
    }

    @Test
    void conflictingValidSourcesFailClosedWithoutChangingEitherFile()
            throws Exception {
        Fixture fixture = fixture(AdminAuthTestFixtures.legacyYaml("\n"));
        writeDestination(fixture, AdminAuthState.empty());
        String sourceBefore = hash(fixture.legacy());
        String destinationBefore = hash(fixture.destination());

        AdminAuthMigrationException failure = assertThrows(
                AdminAuthMigrationException.class,
                () -> bootstrap(fixture, new TestIo()));

        assertEquals(
                AdminAuthMigrationException.Code.AUTHORITATIVE_STATE_CONFLICT,
                failure.code());
        assertEquals(sourceBefore, hash(fixture.legacy()));
        assertEquals(destinationBefore, hash(fixture.destination()));
        assertLegacyPathsPresent(fixture.legacy());
    }

    @Test
    void malformedLegacyWithoutDestinationFailsClosed()
            throws Exception {
        Fixture fixture = fixture("security:\n  enabled: [true\n");
        String sourceBefore = hash(fixture.legacy());

        AdminAuthMigrationException failure = assertThrows(
                AdminAuthMigrationException.class,
                () -> bootstrap(fixture, new TestIo()));

        assertEquals(
                AdminAuthMigrationException.Code.LEGACY_SOURCE_REJECTED,
                failure.code());
        assertFalse(Files.exists(fixture.destination()));
        assertEquals(sourceBefore, hash(fixture.legacy()));
    }

    @Test
    void ambiguousLegacyNameToUuidBindingFailsClosedWithoutGuessing()
            throws Exception {
        String legacy = "security:\n"
                + "  enabled: true\n"
                + "  allowed-staff:\n"
                + "    - FixtureStaff\n"
                + "staff:\n"
                + "  11111111-1111-4111-8111-111111111111:\n"
                + "    name: FixtureStaff\n"
                + "  22222222-2222-4222-8222-222222222222:\n"
                + "    name: FixtureStaff\n"
                + "ui:\n"
                + "  title: Owner\n";
        Fixture fixture = fixture(legacy);
        String before = hash(fixture.legacy());

        AdminAuthMigrationException failure = assertThrows(
                AdminAuthMigrationException.class,
                () -> bootstrap(fixture, new TestIo()));

        assertEquals(
                AdminAuthMigrationException.Code.LEGACY_SOURCE_REJECTED,
                failure.code());
        assertEquals(before, hash(fixture.legacy()));
        assertFalse(Files.exists(fixture.destination()));
    }

    @Test
    void malformedDestinationNeverFallsBackToValidLegacy()
            throws Exception {
        Fixture fixture = fixture(AdminAuthTestFixtures.legacyYaml("\n"));
        Files.createDirectories(fixture.destination().getParent());
        Files.writeString(fixture.destination(), "schema-version: [1\n");
        String sourceBefore = hash(fixture.legacy());
        String destinationBefore = hash(fixture.destination());

        AdminAuthMigrationException failure = assertThrows(
                AdminAuthMigrationException.class,
                () -> bootstrap(fixture, new TestIo()));

        assertEquals(
                AdminAuthMigrationException.Code.PRIVATE_DESTINATION_REJECTED,
                failure.code());
        assertEquals(sourceBefore, hash(fixture.legacy()));
        assertEquals(destinationBefore, hash(fixture.destination()));
    }

    @Test
    void backupFailureKeepsVerifiedPrivateAuthorityAndLegacySource()
            throws Exception {
        Fixture fixture = fixture(AdminAuthTestFixtures.legacyYaml("\n"));
        TestIo io = new TestIo();
        io.failBackup = true;
        String sourceBefore = hash(fixture.legacy());
        List<AdminAuthWarning> warnings = new ArrayList<>();

        AdminAuthMigration.BootstrapResult result = bootstrap(
                fixture, io, warnings);

        assertTrue(result.cleanupPending());
        assertEquals(sourceBefore, hash(fixture.legacy()));
        assertLegacyPathsPresent(fixture.legacy());
        assertTrue(result.store().verifyCredential(
                AdminAuthTestFixtures.STAFF_ID,
                AdminAuthTestFixtures.STAFF_NAME,
                AdminAuthTestFixtures.ORIGINAL_KEY));
        assertTrue(warnings.contains(AdminAuthWarning.LEGACY_BACKUP_FAILED));
    }

    @Test
    void destinationWriteFailureLeavesLegacyAsOnlyValidCopy()
            throws Exception {
        Fixture fixture = fixture(AdminAuthTestFixtures.legacyYaml("\n"));
        TestIo io = new TestIo();
        io.failDestinationWriteNumber = 1;
        String sourceBefore = hash(fixture.legacy());

        AdminAuthMigrationException failure = assertThrows(
                AdminAuthMigrationException.class,
                () -> bootstrap(fixture, io));

        assertEquals(
                AdminAuthMigrationException.Code.DESTINATION_WRITE_FAILED,
                failure.code());
        assertEquals(sourceBefore, hash(fixture.legacy()));
        assertLegacyPathsPresent(fixture.legacy());
    }

    @Test
    void sourceCleanupFailureRetainsVerifiedPrivateAuthorityForRetry()
            throws Exception {
        Fixture fixture = fixture(AdminAuthTestFixtures.legacyYaml("\n"));
        TestIo io = new TestIo();
        io.failLegacyWrite = true;
        String sourceBefore = hash(fixture.legacy());
        List<AdminAuthWarning> warnings = new ArrayList<>();

        AdminAuthMigration.BootstrapResult result = bootstrap(
                fixture, io, warnings);

        assertTrue(result.cleanupPending());
        assertEquals(sourceBefore, hash(fixture.legacy()));
        assertLegacyPathsPresent(fixture.legacy());
        assertTrue(codec.load(fixture.destination())
                .migration().cleanupPending());
        assertTrue(warnings.contains(AdminAuthWarning.LEGACY_CLEANUP_FAILED));

        AdminAuthMigration.BootstrapResult recovered = bootstrap(
                fixture, new TestIo());
        assertFalse(recovered.cleanupPending());
        assertNoLegacyPaths(fixture.legacy());
    }

    @Test
    void concurrentOwnerUiEditIsNeverOverwrittenAndIsPreservedOnRetry()
            throws Exception {
        Fixture fixture = fixture(AdminAuthTestFixtures.legacyYaml("\n"));
        TestIo io = new TestIo();
        io.mutateLegacyAt =
                AdminAuthMigration.Checkpoint.AFTER_BACKUP_VERIFIED;
        List<AdminAuthWarning> warnings = new ArrayList<>();

        AdminAuthMigration.BootstrapResult pending = bootstrap(
                fixture, io, warnings);

        assertTrue(pending.cleanupPending());
        assertTrue(Files.readString(fixture.legacy())
                .contains("owner-late: true"));
        assertLegacyPathsPresent(fixture.legacy());
        assertTrue(warnings.contains(AdminAuthWarning.LEGACY_CLEANUP_FAILED));

        AdminAuthMigration.BootstrapResult recovered = bootstrap(
                fixture, new TestIo());
        assertFalse(recovered.cleanupPending());
        assertNoLegacyPaths(fixture.legacy());
        assertTrue(Files.readString(fixture.legacy())
                .contains("owner-late: true"));
    }

    @Test
    void finalMarkerFailureRecoversWithoutRestoringLegacyAuthority()
            throws Exception {
        Fixture fixture = fixture(AdminAuthTestFixtures.legacyYaml("\n"));
        TestIo io = new TestIo();
        io.failDestinationWriteNumber = 2;
        List<AdminAuthWarning> warnings = new ArrayList<>();

        AdminAuthMigration.BootstrapResult pending = bootstrap(
                fixture, io, warnings);

        assertTrue(pending.cleanupPending());
        assertNoLegacyPaths(fixture.legacy());
        assertTrue(warnings.contains(
                AdminAuthWarning.LEGACY_MARKER_UPDATE_FAILED));

        AdminAuthMigration.BootstrapResult recovered = bootstrap(
                fixture, new TestIo());
        assertFalse(recovered.cleanupPending());
        assertNoLegacyPaths(fixture.legacy());
        assertTrue(recovered.store().verifyCredential(
                AdminAuthTestFixtures.STAFF_ID,
                AdminAuthTestFixtures.STAFF_NAME,
                AdminAuthTestFixtures.ORIGINAL_KEY));
    }

    @ParameterizedTest
    @EnumSource(AdminAuthMigration.Checkpoint.class)
    void restartRecoversAfterEveryPersistedMigrationBoundary(
            AdminAuthMigration.Checkpoint checkpoint
    ) throws Exception {
        Fixture fixture = fixture(AdminAuthTestFixtures.legacyYaml("\r\n"));
        TestIo interrupted = new TestIo();
        interrupted.interruptAt = checkpoint;

        assertThrows(AdminAuthMigrationException.class,
                () -> bootstrap(fixture, interrupted));

        AdminAuthMigration.BootstrapResult recovered = bootstrap(
                fixture, new TestIo());
        assertFalse(recovered.cleanupPending());
        assertNoLegacyPaths(fixture.legacy());
        assertTrue(recovered.store().verifyCredential(
                AdminAuthTestFixtures.STAFF_ID,
                AdminAuthTestFixtures.STAFF_NAME,
                AdminAuthTestFixtures.ORIGINAL_KEY));

        String sourceHash = hash(fixture.legacy());
        String destinationHash = hash(fixture.destination());
        bootstrap(fixture, new TestIo());
        assertEquals(sourceHash, hash(fixture.legacy()));
        assertEquals(destinationHash, hash(fixture.destination()));
    }

    @Test
    void malformedSourceAfterDestinationVerificationKeepsPrivateAuthority()
            throws Exception {
        Fixture fixture = fixture(AdminAuthTestFixtures.legacyYaml("\n"));
        TestIo cleanupFailure = new TestIo();
        cleanupFailure.failLegacyWrite = true;
        bootstrap(fixture, cleanupFailure);
        Files.writeString(fixture.legacy(), "security:\n  enabled: [true\n");
        List<AdminAuthWarning> warnings = new ArrayList<>();

        AdminAuthMigration.BootstrapResult result = bootstrap(
                fixture, new TestIo(), warnings);

        assertTrue(result.cleanupPending());
        assertFalse(result.legacyConfigValid());
        assertTrue(result.store().verifyCredential(
                AdminAuthTestFixtures.STAFF_ID,
                AdminAuthTestFixtures.STAFF_NAME,
                AdminAuthTestFixtures.ORIGINAL_KEY));
        assertTrue(warnings.contains(AdminAuthWarning.LEGACY_CLEANUP_FAILED));
    }

    @Test
    void privateDestinationSymlinkIsRejectedWithoutSourceMutation()
            throws Exception {
        Fixture fixture = fixture(AdminAuthTestFixtures.legacyYaml("\n"));
        Files.createDirectories(fixture.destination().getParent());
        Path target = fixture.pluginData().resolve("outside");
        Files.createDirectory(target);
        try {
            FileLinkTestSupport.createDirectoryLink(
                    fixture.destination(), target);
            String sourceBefore = hash(fixture.legacy());

            assertThrows(AdminAuthMigrationException.class,
                    () -> bootstrap(fixture, new TestIo()));
            assertEquals(sourceBefore, hash(fixture.legacy()));
            assertTrue(Files.isSymbolicLink(fixture.destination())
                    || !Files.isRegularFile(
                    fixture.destination(),
                    java.nio.file.LinkOption.NOFOLLOW_LINKS));
        } finally {
            Files.deleteIfExists(fixture.destination());
        }
    }

    @Test
    void privateBackupIsAnExactCopyBeforeCleanup() throws Exception {
        Fixture fixture = fixture(AdminAuthTestFixtures.legacyYaml("\n"));
        byte[] sourceBefore = Files.readAllBytes(fixture.legacy());
        TestIo interrupted = new TestIo();
        interrupted.interruptAt =
                AdminAuthMigration.Checkpoint.AFTER_BACKUP_VERIFIED;

        assertThrows(AdminAuthMigrationException.class,
                () -> bootstrap(fixture, interrupted));

        Path backupDirectory = fixture.destination().getParent()
                .resolve("backups")
                .resolve("admin-auth-migration");
        List<Path> backups;
        try (var files = Files.list(backupDirectory)) {
            backups = files.toList();
        }
        assertEquals(1, backups.size());
        assertEquals(
                AdminAuthTestFixtures.sha256(sourceBefore),
                hash(backups.getFirst()));
        assertEquals(
                AdminAuthTestFixtures.sha256(sourceBefore),
                hash(fixture.legacy()));
    }

    private AdminAuthMigration.BootstrapResult bootstrap(
            Fixture fixture,
            TestIo io
    ) throws AdminAuthMigrationException {
        return bootstrap(fixture, io, new ArrayList<>());
    }

    private AdminAuthMigration.BootstrapResult bootstrap(
            Fixture fixture,
            TestIo io,
            List<AdminAuthWarning> warnings
    ) throws AdminAuthMigrationException {
        io.legacy = fixture.legacy();
        io.destination = fixture.destination();
        return AdminAuthMigration.bootstrap(
                fixture.pluginData(),
                fixture.legacy(),
                warnings::add,
                new SecureRandom(),
                io);
    }

    private Fixture fixture(String legacyContents) throws Exception {
        Path pluginData = temporaryFolder.resolve("plugin");
        Files.createDirectory(pluginData);
        Path legacy = pluginData.resolve("admin-panel.yml");
        Files.writeString(legacy, legacyContents);
        Path destination = pluginData.resolve(
                AdminAuthMigration.PRIVATE_RELATIVE_PATH);
        return new Fixture(pluginData, legacy, destination);
    }

    private void writeDestination(Fixture fixture, AdminAuthState state)
            throws Exception {
        Files.createDirectories(fixture.destination().getParent());
        Files.writeString(fixture.destination(), codec.encode(state));
    }

    private static void assertNoLegacyPaths(Path source) throws Exception {
        var yaml = StrictYamlConfigLoader.load(source).yaml();
        for (String path : LegacyAdminAuthSnapshot.LEGACY_PATHS) {
            assertFalse(yaml.contains(path));
        }
    }

    private static void assertLegacyPathsPresent(Path source) throws Exception {
        var yaml = StrictYamlConfigLoader.load(source).yaml();
        assertTrue(yaml.contains("security.allowed-staff"));
        assertTrue(yaml.contains("staff"));
    }

    private static String hash(Path file) throws Exception {
        return AdminAuthTestFixtures.sha256(Files.readAllBytes(file));
    }

    private record Fixture(
            Path pluginData,
            Path legacy,
            Path destination
    ) {
    }

    private static final class TestIo
            implements AdminAuthMigration.MigrationIo {
        private final List<Path> securedDirectories = new ArrayList<>();
        private final List<Path> securedFiles = new ArrayList<>();
        private final AtomicInteger destinationWrites = new AtomicInteger();
        private Path legacy;
        private Path destination;
        private boolean failBackup;
        private boolean failLegacyWrite;
        private int failDestinationWriteNumber;
        private AdminAuthMigration.Checkpoint interruptAt;
        private AdminAuthMigration.Checkpoint mutateLegacyAt;

        @Override
        public void write(Path target, String contents) throws IOException {
            if (target.toAbsolutePath().normalize()
                    .equals(destination.toAbsolutePath().normalize())) {
                int write = destinationWrites.incrementAndGet();
                if (write == failDestinationWriteNumber) {
                    throw new IOException("fixture destination failure");
                }
            }
            if (failLegacyWrite && target.toAbsolutePath().normalize()
                    .equals(legacy.toAbsolutePath().normalize())) {
                throw new IOException("fixture legacy cleanup failure");
            }
            AtomicConfigWriter.writeUtf8(target, contents);
        }

        @Override
        public Path backup(Path source, Path backupDirectory)
                throws IOException {
            if (failBackup) {
                throw new IOException("fixture backup failure");
            }
            return ConfigBackups.backupRequired(source, backupDirectory);
        }

        @Override
        public void secureDirectory(Path directory) {
            securedDirectories.add(directory.toAbsolutePath().normalize());
        }

        @Override
        public void secureFile(Path file) {
            securedFiles.add(file.toAbsolutePath().normalize());
        }

        @Override
        public void checkpoint(AdminAuthMigration.Checkpoint checkpoint)
                throws IOException {
            if (checkpoint == mutateLegacyAt) {
                Files.writeString(
                        legacy,
                        "owner-late: true\n",
                        java.nio.file.StandardOpenOption.APPEND);
            }
            if (checkpoint == interruptAt) {
                throw new IOException("fixture interruption");
            }
        }
    }
}
