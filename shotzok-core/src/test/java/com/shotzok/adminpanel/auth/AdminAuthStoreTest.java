package com.shotzok.adminpanel.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AdminAuthStoreTest {
    private static final Clock FIXED_CLOCK = Clock.fixed(
            Instant.parse("2026-08-02T12:00:00Z"), ZoneOffset.UTC);

    @TempDir
    Path temporaryFolder;

    private final AdminAuthYamlCodec codec = new AdminAuthYamlCodec();

    @Test
    void initialCredentialIsAcknowledgedOnceOnlyAfterReadBack()
            throws Exception {
        Path file = write(AdminAuthTestFixtures.emptyAuthorizedState());
        String before = AdminAuthTestFixtures.sha256(Files.readAllBytes(file));
        AdminAuthStore store = AdminAuthStore.open(
                file, AdminAuthWarningSink.ignoring(), new SecureRandom());

        CredentialPersistenceResult result = store.ensureCredential(
                AdminAuthTestFixtures.STAFF_ID,
                AdminAuthTestFixtures.STAFF_NAME,
                16);

        assertEquals(CredentialPersistenceResult.Status.CREATED, result.status());
        String acknowledged = result.consumeAcknowledgedCredential();
        assertNotNull(acknowledged);
        assertNull(result.consumeAcknowledgedCredential());
        assertTrue(store.verifyCredential(
                AdminAuthTestFixtures.STAFF_ID,
                AdminAuthTestFixtures.STAFF_NAME,
                acknowledged));
        assertNotEquals(before,
                AdminAuthTestFixtures.sha256(Files.readAllBytes(file)));

        AdminAuthStore restarted = AdminAuthStore.open(
                file, AdminAuthWarningSink.ignoring(), new SecureRandom());
        assertTrue(restarted.verifyCredential(
                AdminAuthTestFixtures.STAFF_ID,
                AdminAuthTestFixtures.STAFF_NAME,
                acknowledged));
        CredentialPersistenceResult second = restarted.ensureCredential(
                AdminAuthTestFixtures.STAFF_ID,
                AdminAuthTestFixtures.STAFF_NAME,
                16);
        assertEquals(CredentialPersistenceResult.Status.UNCHANGED,
                second.status());
        assertNull(second.consumeAcknowledgedCredential());
    }

    @Test
    void resetReplacesCredentialDurablyAndInvalidatesSession() throws Exception {
        Path file = write(AdminAuthTestFixtures.credentialState(true));
        AdminAuthStore store = AdminAuthStore.open(
                file, AdminAuthWarningSink.ignoring(), new SecureRandom());

        CredentialPersistenceResult result = store.ensureCredential(
                AdminAuthTestFixtures.STAFF_ID,
                AdminAuthTestFixtures.STAFF_NAME,
                16);

        assertEquals(CredentialPersistenceResult.Status.RESET, result.status());
        assertTrue(result.invalidatesSession());
        String acknowledged = result.consumeAcknowledgedCredential();
        assertNotNull(acknowledged);
        assertFalse(store.verifyCredential(
                AdminAuthTestFixtures.STAFF_ID,
                AdminAuthTestFixtures.STAFF_NAME,
                AdminAuthTestFixtures.ORIGINAL_KEY));
        assertTrue(store.verifyCredential(
                AdminAuthTestFixtures.STAFF_ID,
                AdminAuthTestFixtures.STAFF_NAME,
                acknowledged));

        AdminAuthStore restarted = AdminAuthStore.open(
                file, AdminAuthWarningSink.ignoring(), new SecureRandom());
        assertTrue(restarted.verifyCredential(
                AdminAuthTestFixtures.STAFF_ID,
                AdminAuthTestFixtures.STAFF_NAME,
                acknowledged));
    }

    @Test
    void staffRenamePersistsHistoryWithoutChangingCredential()
            throws Exception {
        Path file = write(AdminAuthTestFixtures.credentialState(false));
        AdminAuthStore store = AdminAuthStore.open(
                file, AdminAuthWarningSink.ignoring(), new SecureRandom());
        String renamed = "RenamedFixture";

        CredentialPersistenceResult result = store.ensureCredential(
                AdminAuthTestFixtures.STAFF_ID, renamed, 16);

        assertEquals(CredentialPersistenceResult.Status.IDENTITY_UPDATED,
                result.status());
        assertTrue(store.verifyCredential(
                AdminAuthTestFixtures.STAFF_ID,
                renamed,
                AdminAuthTestFixtures.ORIGINAL_KEY));
        AdminAuthStore restarted = AdminAuthStore.open(
                file, AdminAuthWarningSink.ignoring(), new SecureRandom());
        AdminAuthState.IdentityRecord identity = restarted.snapshot()
                .identities().get(AdminAuthTestFixtures.STAFF_ID);
        assertEquals(renamed, identity.currentName());
        assertTrue(identity.historicalNames().stream().anyMatch(
                value -> value.equalsIgnoreCase(
                        AdminAuthTestFixtures.STAFF_NAME)));
    }

    @Test
    void failedCreateReturnsNoCredentialAndLeavesDiskAndMemoryUnchanged()
            throws Exception {
        AdminAuthState initial = AdminAuthTestFixtures.emptyAuthorizedState();
        Path file = write(initial);
        String raw = Files.readString(file);
        String before = AdminAuthTestFixtures.sha256(Files.readAllBytes(file));
        List<AdminAuthWarning> warnings = new ArrayList<>();
        AdminAuthStore store = AdminAuthStore.forTesting(
                file,
                initial,
                raw,
                (target, contents) -> {
                    throw new java.io.IOException("fixture write failure");
                },
                (target, sink) -> {
                },
                warnings::add,
                new AdminCredentialGenerator(new SecureRandom()),
                FIXED_CLOCK);

        CredentialPersistenceResult result = store.ensureCredential(
                AdminAuthTestFixtures.STAFF_ID,
                AdminAuthTestFixtures.STAFF_NAME,
                16);

        assertEquals(CredentialPersistenceResult.Status.FAILED, result.status());
        assertEquals(CredentialPersistenceResult.Failure.PERSISTENCE_FAILED,
                result.failure());
        assertNull(result.consumeAcknowledgedCredential());
        assertEquals(before,
                AdminAuthTestFixtures.sha256(Files.readAllBytes(file)));
        assertTrue(store.snapshot().credentials().isEmpty());
        assertTrue(warnings.contains(AdminAuthWarning.PERSISTENCE_FAILED));
    }

    @Test
    void failedResetRetainsOldCredentialAndPendingReset() throws Exception {
        AdminAuthState initial = AdminAuthTestFixtures.credentialState(true);
        Path file = write(initial);
        String raw = Files.readString(file);
        String before = AdminAuthTestFixtures.sha256(Files.readAllBytes(file));
        AdminAuthStore store = AdminAuthStore.forTesting(
                file,
                initial,
                raw,
                (target, contents) -> {
                    throw new java.io.IOException("fixture write failure");
                },
                (target, sink) -> {
                },
                AdminAuthWarningSink.ignoring(),
                new AdminCredentialGenerator(new SecureRandom()),
                FIXED_CLOCK);

        CredentialPersistenceResult result = store.ensureCredential(
                AdminAuthTestFixtures.STAFF_ID,
                AdminAuthTestFixtures.STAFF_NAME,
                16);

        assertEquals(CredentialPersistenceResult.Status.FAILED, result.status());
        assertNull(result.consumeAcknowledgedCredential());
        assertTrue(store.verifyCredential(
                AdminAuthTestFixtures.STAFF_ID,
                AdminAuthTestFixtures.STAFF_NAME,
                AdminAuthTestFixtures.ORIGINAL_KEY));
        assertTrue(store.snapshot().hasPendingReset(
                AdminAuthTestFixtures.STAFF_ID,
                AdminAuthTestFixtures.STAFF_NAME));
        assertEquals(before,
                AdminAuthTestFixtures.sha256(Files.readAllBytes(file)));
    }

    @Test
    void concurrentResetRequestsAcknowledgeExactlyOneCredential()
            throws Exception {
        Path file = write(AdminAuthTestFixtures.credentialState(true));
        AdminAuthStore store = AdminAuthStore.open(
                file, AdminAuthWarningSink.ignoring(), new SecureRandom());
        var executor = Executors.newFixedThreadPool(2);
        try {
            Callable<CredentialPersistenceResult> reset = () ->
                    store.ensureCredential(
                            AdminAuthTestFixtures.STAFF_ID,
                            AdminAuthTestFixtures.STAFF_NAME,
                            16);
            List<Future<CredentialPersistenceResult>> futures =
                    executor.invokeAll(List.of(reset, reset));
            List<CredentialPersistenceResult> results = futures.stream()
                    .map(future -> {
                        try {
                            return future.get();
                        } catch (Exception exception) {
                            throw new AssertionError("Concurrent fixture failed.");
                        }
                    })
                    .toList();

            assertEquals(1L, results.stream().filter(result ->
                    result.status()
                            == CredentialPersistenceResult.Status.RESET).count());
            assertEquals(1L, results.stream().filter(result ->
                    result.consumeAcknowledgedCredential() != null).count());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void failedReloadKeepsLastValidatedMemoryButBlocksWrites()
            throws Exception {
        Path file = write(AdminAuthTestFixtures.credentialState(false));
        List<AdminAuthWarning> warnings = new ArrayList<>();
        AdminAuthStore store = AdminAuthStore.open(
                file, warnings::add, new SecureRandom());
        Files.writeString(file, "schema-version: [1\n");

        assertFalse(store.reload());
        assertTrue(store.verifyCredential(
                AdminAuthTestFixtures.STAFF_ID,
                AdminAuthTestFixtures.STAFF_NAME,
                AdminAuthTestFixtures.ORIGINAL_KEY));
        CredentialPersistenceResult result = store.ensureCredential(
                AdminAuthTestFixtures.STAFF_ID,
                "AnotherName",
                16);
        assertEquals(
                CredentialPersistenceResult.Failure.DISK_STATE_REJECTED,
                result.failure());
        assertNull(result.consumeAcknowledgedCredential());
        assertTrue(warnings.contains(AdminAuthWarning.RELOAD_REJECTED));
    }

    @Test
    void permissionFallbackDoesNotExposeOrPrecedeDurableAcknowledgement()
            throws Exception {
        AdminAuthState initial = AdminAuthTestFixtures.emptyAuthorizedState();
        Path file = write(initial);
        List<AdminAuthWarning> warnings = new ArrayList<>();
        AdminAuthStore store = AdminAuthStore.forTesting(
                file,
                initial,
                Files.readString(file),
                com.shotzok.core.AtomicConfigWriter::writeUtf8,
                (target, sink) -> sink.warn(
                        AdminAuthWarning.PERMISSIONS_UNSUPPORTED),
                warnings::add,
                new AdminCredentialGenerator(new SecureRandom()),
                FIXED_CLOCK);

        CredentialPersistenceResult result = store.ensureCredential(
                AdminAuthTestFixtures.STAFF_ID,
                AdminAuthTestFixtures.STAFF_NAME,
                16);

        assertEquals(CredentialPersistenceResult.Status.CREATED, result.status());
        assertNotNull(result.consumeAcknowledgedCredential());
        assertTrue(warnings.contains(AdminAuthWarning.PERMISSIONS_UNSUPPORTED));
    }

    private Path write(AdminAuthState state) throws Exception {
        Path file = temporaryFolder.resolve("admin-auth.yml");
        Files.writeString(file, codec.encode(state));
        return file;
    }
}
