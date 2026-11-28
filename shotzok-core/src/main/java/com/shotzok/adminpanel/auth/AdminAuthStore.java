package com.shotzok.adminpanel.auth;

import com.shotzok.core.AtomicConfigWriter;
import com.shotzok.core.StrictYamlConfigLoader;
import java.io.IOException;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.Objects;
import java.util.UUID;

/** Strict, serialized and read-after-write-verified private authentication store. */
public final class AdminAuthStore {
    @FunctionalInterface
    interface SnapshotWriter {
        void write(Path target, String contents) throws IOException;
    }

    @FunctionalInterface
    interface PermissionApplier {
        void secure(Path target, AdminAuthWarningSink warnings);
    }

    private final Path file;
    private final AdminAuthYamlCodec codec;
    private final SnapshotWriter writer;
    private final PermissionApplier permissionApplier;
    private final AdminAuthWarningSink warnings;
    private final AdminCredentialGenerator credentialGenerator;
    private final Clock clock;
    private AdminAuthState state;
    private String rawSnapshot;
    private boolean writesBlocked;

    private AdminAuthStore(
            Path file,
            AdminAuthState state,
            String rawSnapshot,
            AdminAuthYamlCodec codec,
            SnapshotWriter writer,
            PermissionApplier permissionApplier,
            AdminAuthWarningSink warnings,
            AdminCredentialGenerator credentialGenerator,
            Clock clock
    ) {
        this.file = file.toAbsolutePath().normalize();
        this.state = Objects.requireNonNull(state, "state");
        this.rawSnapshot = Objects.requireNonNull(rawSnapshot, "rawSnapshot");
        this.codec = Objects.requireNonNull(codec, "codec");
        this.writer = Objects.requireNonNull(writer, "writer");
        this.permissionApplier = Objects.requireNonNull(
                permissionApplier, "permissionApplier");
        this.warnings = Objects.requireNonNull(warnings, "warnings");
        this.credentialGenerator = Objects.requireNonNull(
                credentialGenerator, "credentialGenerator");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    static AdminAuthStore fromValidated(
            Path file,
            AdminAuthState state,
            String rawSnapshot,
            AdminAuthYamlCodec codec,
            AdminAuthWarningSink warnings,
            SecureRandom random
    ) {
        PrivateFilePermissions permissions = new PrivateFilePermissions();
        return new AdminAuthStore(
                file,
                state,
                rawSnapshot,
                codec,
                AtomicConfigWriter::writeUtf8,
                (target, sink) -> permissions.secureFile(target, sink),
                warnings,
                new AdminCredentialGenerator(random),
                Clock.systemUTC());
    }

    static AdminAuthStore open(
            Path file,
            AdminAuthWarningSink warnings,
            SecureRandom random
    ) throws IOException {
        AdminAuthYamlCodec codec = new AdminAuthYamlCodec();
        StrictYamlConfigLoader.LoadedYaml loaded =
                StrictYamlConfigLoader.load(file);
        AdminAuthState state = codec.decode(loaded);
        return fromValidated(
                file, state, loaded.raw(), codec, warnings, random);
    }

    static AdminAuthStore forTesting(
            Path file,
            AdminAuthState state,
            String rawSnapshot,
            SnapshotWriter writer,
            PermissionApplier permissionApplier,
            AdminAuthWarningSink warnings,
            AdminCredentialGenerator credentialGenerator,
            Clock clock
    ) {
        return new AdminAuthStore(
                file,
                state,
                rawSnapshot,
                new AdminAuthYamlCodec(),
                writer,
                permissionApplier,
                warnings,
                credentialGenerator,
                clock);
    }

    public synchronized boolean isAuthorized(UUID uuid, String currentName) {
        return state.isAuthorized(uuid, currentName);
    }

    public synchronized boolean verifyCredential(
            UUID uuid,
            String currentName,
            String input
    ) {
        if (!state.isAuthorized(uuid, currentName)) {
            return false;
        }
        AdminAuthState.CredentialRecord credential =
                state.credentials().get(uuid);
        return credential != null
                && AdminCredentialGenerator.matches(input, credential);
    }

    public synchronized CredentialPersistenceResult ensureCredential(
            UUID uuid,
            String currentName,
            int configuredLength
    ) {
        Objects.requireNonNull(uuid, "uuid");
        final String checkedName;
        try {
            checkedName = AdminAuthState.requireName(currentName);
        } catch (IllegalArgumentException exception) {
            return CredentialPersistenceResult.failure(
                    CredentialPersistenceResult.Failure.INVALID_IDENTITY);
        }
        if (!state.isAuthorized(uuid, checkedName)) {
            return CredentialPersistenceResult.success(
                    CredentialPersistenceResult.Status.NOT_AUTHORIZED);
        }
        if (writesBlocked || !diskStillMatchesMemory()) {
            return CredentialPersistenceResult.failure(
                    CredentialPersistenceResult.Failure.DISK_STATE_REJECTED);
        }

        boolean reset = state.hasPendingReset(uuid, checkedName);
        AdminAuthState reconciled = state.reconcileIdentity(uuid, checkedName);
        AdminAuthState.CredentialRecord existing =
                reconciled.credentials().get(uuid);
        if (existing != null && !reset) {
            if (reconciled.equals(state)) {
                return CredentialPersistenceResult.success(
                        CredentialPersistenceResult.Status.UNCHANGED);
            }
            if (!persist(reconciled)) {
                return CredentialPersistenceResult.failure(
                        CredentialPersistenceResult.Failure.PERSISTENCE_FAILED);
            }
            return CredentialPersistenceResult.success(
                    CredentialPersistenceResult.Status.IDENTITY_UPDATED);
        }

        final AdminCredentialGenerator.GeneratedCredential generated;
        try {
            generated = credentialGenerator.generate(
                    configuredLength, clock.instant());
        } catch (RuntimeException exception) {
            warnings.warn(AdminAuthWarning.PERSISTENCE_FAILED);
            return CredentialPersistenceResult.failure(
                    CredentialPersistenceResult.Failure.PERSISTENCE_FAILED);
        }
        AdminAuthState candidate = reconciled.withCredential(
                uuid, generated.storedCredential(), checkedName);
        if (!persist(candidate)) {
            return CredentialPersistenceResult.failure(
                    CredentialPersistenceResult.Failure.PERSISTENCE_FAILED);
        }
        return CredentialPersistenceResult.acknowledged(
                reset
                        ? CredentialPersistenceResult.Status.RESET
                        : CredentialPersistenceResult.Status.CREATED,
                generated.rawKey());
    }

    /** Strict reload that publishes only a fully validated replacement snapshot. */
    public synchronized boolean reload() {
        try {
            StrictYamlConfigLoader.LoadedYaml loaded =
                    StrictYamlConfigLoader.load(file);
            AdminAuthState replacement = codec.decode(loaded);
            permissionApplier.secure(file, warnings);
            state = replacement;
            rawSnapshot = loaded.raw();
            writesBlocked = false;
            return true;
        } catch (IOException | RuntimeException exception) {
            warnings.warn(AdminAuthWarning.RELOAD_REJECTED);
            return false;
        }
    }

    synchronized boolean cleanupPending() {
        return state.migration().cleanupPending();
    }

    synchronized AdminAuthState snapshot() {
        return state;
    }

    private boolean diskStillMatchesMemory() {
        try {
            StrictYamlConfigLoader.LoadedYaml loaded =
                    StrictYamlConfigLoader.load(file);
            AdminAuthState disk = codec.decode(loaded);
            if (!disk.equals(state)) {
                warnings.warn(AdminAuthWarning.RELOAD_REJECTED);
                return false;
            }
            rawSnapshot = loaded.raw();
            return true;
        } catch (IOException | RuntimeException exception) {
            warnings.warn(AdminAuthWarning.RELOAD_REJECTED);
            return false;
        }
    }

    private boolean persist(AdminAuthState candidate) {
        AdminAuthState previousState = state;
        String previousRaw = rawSnapshot;
        try {
            writer.write(file, codec.encode(candidate));
            permissionApplier.secure(file, warnings);
            StrictYamlConfigLoader.LoadedYaml verified =
                    StrictYamlConfigLoader.load(file);
            AdminAuthState persisted = codec.decode(verified);
            if (!persisted.equals(candidate)) {
                throw new IOException(
                        "Private authentication read-back did not match.");
            }
            state = persisted;
            rawSnapshot = verified.raw();
            return true;
        } catch (IOException | RuntimeException exception) {
            warnings.warn(AdminAuthWarning.PERSISTENCE_FAILED);
            restorePreviousSnapshot(previousState, previousRaw);
            return false;
        }
    }

    private void restorePreviousSnapshot(
            AdminAuthState previousState,
            String previousRaw
    ) {
        try {
            StrictYamlConfigLoader.LoadedYaml current =
                    StrictYamlConfigLoader.load(file);
            if (codec.decode(current).equals(previousState)) {
                rawSnapshot = current.raw();
                return;
            }
        } catch (IOException | RuntimeException ignored) {
            // A bounded restore is attempted below from the last validated raw snapshot.
        }
        try {
            AtomicConfigWriter.writeUtf8(file, previousRaw);
            permissionApplier.secure(file, warnings);
            StrictYamlConfigLoader.LoadedYaml restored =
                    StrictYamlConfigLoader.load(file);
            if (!codec.decode(restored).equals(previousState)) {
                throw new IOException(
                        "Private authentication rollback verification failed.");
            }
            rawSnapshot = restored.raw();
        } catch (IOException | RuntimeException exception) {
            writesBlocked = true;
            warnings.warn(AdminAuthWarning.ROLLBACK_FAILED);
        }
    }
}
