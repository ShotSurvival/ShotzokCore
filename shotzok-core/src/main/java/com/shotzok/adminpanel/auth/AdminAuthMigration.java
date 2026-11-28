package com.shotzok.adminpanel.auth;

import com.shotzok.core.AtomicConfigWriter;
import com.shotzok.core.ConfigBackups;
import com.shotzok.core.StrictYamlConfigLoader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.bukkit.configuration.ConfigurationSection;

/** Restart-safe one-time migration into the private admin authentication store. */
public final class AdminAuthMigration {
    public static final String PRIVATE_RELATIVE_PATH =
            "data/private/admin-auth.yml";

    enum Checkpoint {
        AFTER_DESTINATION_VERIFIED,
        AFTER_BACKUP_VERIFIED,
        AFTER_SOURCE_CLEANUP_VERIFIED
    }

    interface MigrationIo {
        void write(Path target, String contents) throws IOException;

        Path backup(Path source, Path backupDirectory) throws IOException;

        void secureDirectory(Path directory);

        void secureFile(Path file);

        void checkpoint(Checkpoint checkpoint) throws IOException;
    }

    public record BootstrapResult(
            AdminAuthStore store,
            boolean cleanupPending,
            boolean legacyConfigValid
    ) {
        public BootstrapResult {
            Objects.requireNonNull(store, "store");
        }
    }

    private AdminAuthMigration() {
    }

    public static BootstrapResult bootstrap(
            Path pluginDataDirectory,
            Path legacyAdminPanel,
            AdminAuthWarningSink warnings,
            SecureRandom random
    ) throws AdminAuthMigrationException {
        Objects.requireNonNull(warnings, "warnings");
        PrivateFilePermissions permissions = new PrivateFilePermissions();
        MigrationIo io = new MigrationIo() {
            @Override
            public void write(Path target, String contents) throws IOException {
                AtomicConfigWriter.writeUtf8(target, contents);
            }

            @Override
            public Path backup(Path source, Path backupDirectory)
                    throws IOException {
                return ConfigBackups.backupRequired(source, backupDirectory);
            }

            @Override
            public void secureDirectory(Path directory) {
                permissions.secureDirectory(directory, warnings);
            }

            @Override
            public void secureFile(Path file) {
                permissions.secureFile(file, warnings);
            }

            @Override
            public void checkpoint(Checkpoint checkpoint) {
                // Production checkpoints are restart boundaries only.
            }
        };
        return bootstrap(
                pluginDataDirectory,
                legacyAdminPanel,
                warnings,
                random,
                io);
    }

    static BootstrapResult bootstrap(
            Path pluginDataDirectory,
            Path legacyAdminPanel,
            AdminAuthWarningSink warnings,
            SecureRandom random,
            MigrationIo io
    ) throws AdminAuthMigrationException {
        Objects.requireNonNull(pluginDataDirectory, "pluginDataDirectory");
        Objects.requireNonNull(legacyAdminPanel, "legacyAdminPanel");
        Objects.requireNonNull(warnings, "warnings");
        Objects.requireNonNull(random, "random");
        Objects.requireNonNull(io, "io");

        Path pluginData = pluginDataDirectory.toAbsolutePath().normalize();
        Path dataDirectory = pluginData.resolve("data");
        Path privateDirectory = dataDirectory.resolve("private");
        Path destination = privateDirectory.resolve("admin-auth.yml");
        Path privateBackups = privateDirectory
                .resolve("backups")
                .resolve("admin-auth-migration");
        try {
            ensureDirectory(pluginData, false, io);
            ensureDirectory(dataDirectory, false, io);
            ensureDirectory(privateDirectory, true, io);
        } catch (IOException exception) {
            throw new AdminAuthMigrationException(
                    AdminAuthMigrationException.Code.PRIVATE_PATH_REJECTED);
        }

        AdminAuthYamlCodec codec = new AdminAuthYamlCodec();
        LoadedDestination loadedDestination = loadDestination(
                destination, codec, io);

        final LegacyAdminAuthSnapshot legacy;
        try {
            legacy = LegacyAdminAuthSnapshot.load(legacyAdminPanel);
        } catch (IOException | RuntimeException exception) {
            if (loadedDestination != null) {
                warnings.warn(AdminAuthWarning.LEGACY_CLEANUP_FAILED);
                AdminAuthStore store = store(
                        destination,
                        loadedDestination,
                        codec,
                        warnings,
                        random);
                return new BootstrapResult(
                        store,
                        loadedDestination.state().migration().cleanupPending(),
                        false);
            }
            throw new AdminAuthMigrationException(
                    AdminAuthMigrationException.Code.LEGACY_SOURCE_REJECTED);
        }

        if (loadedDestination == null) {
            AdminAuthState imported = legacy.state();
            if (legacy.hasLegacyPaths()) {
                imported = imported.withMigration(
                        AdminAuthState.MigrationState.pending(
                                codec.fingerprint(imported)));
            }
            loadedDestination = writeDestination(
                    destination, imported, codec, io);
            checkpoint(io, Checkpoint.AFTER_DESTINATION_VERIFIED);
        }

        if (!legacy.hasLegacyPaths()) {
            if (loadedDestination.state().migration().cleanupPending()) {
                AdminAuthState complete = loadedDestination.state()
                        .withMigration(AdminAuthState.MigrationState.complete());
                try {
                    loadedDestination = writeDestination(
                            destination, complete, codec, io);
                } catch (AdminAuthMigrationException exception) {
                    warnings.warn(AdminAuthWarning.LEGACY_MARKER_UPDATE_FAILED);
                }
            }
            AdminAuthStore store = store(
                    destination,
                    loadedDestination,
                    codec,
                    warnings,
                    random);
            return new BootstrapResult(
                    store,
                    loadedDestination.state().migration().cleanupPending(),
                    true);
        }

        String legacyFingerprint = codec.fingerprint(legacy.state());
        if (loadedDestination.state().migration().cleanupPending()) {
            if (!loadedDestination.state().migration()
                    .legacyStateFingerprint().equals(legacyFingerprint)) {
                throw new AdminAuthMigrationException(
                        AdminAuthMigrationException.Code
                                .AUTHORITATIVE_STATE_CONFLICT);
            }
        } else {
            if (!loadedDestination.state().sameAuthorityAs(legacy.state())) {
                throw new AdminAuthMigrationException(
                        AdminAuthMigrationException.Code
                                .AUTHORITATIVE_STATE_CONFLICT);
            }
            AdminAuthState pending = loadedDestination.state().withMigration(
                    AdminAuthState.MigrationState.pending(legacyFingerprint));
            loadedDestination = writeDestination(
                    destination, pending, codec, io);
            checkpoint(io, Checkpoint.AFTER_DESTINATION_VERIFIED);
        }

        try {
            assertLegacySourceUnchanged(
                    legacyAdminPanel, legacy.loaded().raw());
            ensureDirectory(privateDirectory.resolve("backups"), true, io);
            ensureDirectory(privateBackups, true, io);
            Path backup = io.backup(legacyAdminPanel, privateBackups);
            io.secureFile(backup);
            if (Files.isSymbolicLink(backup)
                    || !Files.isRegularFile(backup, LinkOption.NOFOLLOW_LINKS)
                    || Files.mismatch(legacyAdminPanel, backup) != -1L) {
                throw new IOException("Private migration backup verification failed.");
            }
            assertLegacySourceUnchanged(
                    legacyAdminPanel, legacy.loaded().raw());
        } catch (IOException | RuntimeException exception) {
            warnings.warn(AdminAuthWarning.LEGACY_BACKUP_FAILED);
            AdminAuthStore store = store(
                    destination,
                    loadedDestination,
                    codec,
                    warnings,
                    random);
            return new BootstrapResult(store, true, true);
        }
        checkpoint(io, Checkpoint.AFTER_BACKUP_VERIFIED);

        try {
            assertLegacySourceUnchanged(
                    legacyAdminPanel, legacy.loaded().raw());
            String cleaned = new LegacyAdminAuthCleaner().remove(
                    legacy.loaded().raw(), legacy.presentLegacyPaths());
            StrictYamlConfigLoader.LoadedYaml cleanedYaml =
                    StrictYamlConfigLoader.parse("admin-panel.yml", cleaned);
            assertCleaned(legacy, cleanedYaml);
            assertLegacySourceUnchanged(
                    legacyAdminPanel, legacy.loaded().raw());
            io.write(legacyAdminPanel, cleaned);
            StrictYamlConfigLoader.LoadedYaml verified =
                    StrictYamlConfigLoader.load(legacyAdminPanel);
            if (!verified.raw().equals(cleaned)) {
                throw new IOException("Legacy cleanup read-back differs.");
            }
            assertCleaned(legacy, verified);
        } catch (IOException | RuntimeException exception) {
            warnings.warn(AdminAuthWarning.LEGACY_CLEANUP_FAILED);
            AdminAuthStore store = store(
                    destination,
                    loadedDestination,
                    codec,
                    warnings,
                    random);
            return new BootstrapResult(store, true, true);
        }
        checkpoint(io, Checkpoint.AFTER_SOURCE_CLEANUP_VERIFIED);

        try {
            loadedDestination = writeDestination(
                    destination,
                    loadedDestination.state().withMigration(
                            AdminAuthState.MigrationState.complete()),
                    codec,
                    io);
        } catch (AdminAuthMigrationException exception) {
            warnings.warn(AdminAuthWarning.LEGACY_MARKER_UPDATE_FAILED);
        }
        AdminAuthStore store = store(
                destination,
                loadedDestination,
                codec,
                warnings,
                random);
        return new BootstrapResult(
                store,
                loadedDestination.state().migration().cleanupPending(),
                true);
    }

    private static LoadedDestination loadDestination(
            Path destination,
            AdminAuthYamlCodec codec,
            MigrationIo io
    ) throws AdminAuthMigrationException {
        if (!Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        try {
            StrictYamlConfigLoader.LoadedYaml loaded =
                    StrictYamlConfigLoader.load(destination);
            AdminAuthState state = codec.decode(loaded);
            io.secureFile(destination);
            return new LoadedDestination(state, loaded.raw());
        } catch (IOException | RuntimeException exception) {
            throw new AdminAuthMigrationException(
                    AdminAuthMigrationException.Code.PRIVATE_DESTINATION_REJECTED);
        }
    }

    private static LoadedDestination writeDestination(
            Path destination,
            AdminAuthState state,
            AdminAuthYamlCodec codec,
            MigrationIo io
    ) throws AdminAuthMigrationException {
        try {
            io.write(destination, codec.encode(state));
            io.secureFile(destination);
            StrictYamlConfigLoader.LoadedYaml verified =
                    StrictYamlConfigLoader.load(destination);
            AdminAuthState readBack = codec.decode(verified);
            if (!readBack.equals(state)) {
                throw new IOException(
                        "Private destination read-back differs.");
            }
            return new LoadedDestination(readBack, verified.raw());
        } catch (IOException | RuntimeException exception) {
            throw new AdminAuthMigrationException(
                    AdminAuthMigrationException.Code.DESTINATION_WRITE_FAILED);
        }
    }

    private static AdminAuthStore store(
            Path destination,
            LoadedDestination loaded,
            AdminAuthYamlCodec codec,
            AdminAuthWarningSink warnings,
            SecureRandom random
    ) {
        return AdminAuthStore.fromValidated(
                destination,
                loaded.state(),
                loaded.raw(),
                codec,
                warnings,
                random);
    }

    private static void ensureDirectory(
            Path directory,
            boolean privateDirectory,
            MigrationIo io
    ) throws IOException {
        Path normalized = directory.toAbsolutePath().normalize();
        if (Files.exists(normalized, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.isSymbolicLink(normalized)
                    || !Files.isDirectory(
                    normalized, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Required authentication path is unsafe.");
            }
        } else {
            Path parent = normalized.getParent();
            if (parent == null
                    || Files.isSymbolicLink(parent)
                    || !Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Authentication parent path is unsafe.");
            }
            Files.createDirectory(normalized);
        }
        if (privateDirectory) {
            io.secureDirectory(normalized);
        }
    }

    private static void assertCleaned(
            LegacyAdminAuthSnapshot legacy,
            StrictYamlConfigLoader.LoadedYaml cleaned
    ) throws IOException {
        for (String path : LegacyAdminAuthSnapshot.LEGACY_PATHS) {
            if (cleaned.yaml().contains(path)) {
                throw new IOException(
                        "Legacy authentication cleanup left a sensitive path.");
            }
        }
        Map<String, Object> expected = unrelatedLeaves(legacy.loaded().yaml());
        Map<String, Object> actual = unrelatedLeaves(cleaned.yaml());
        if (!expected.equals(actual)) {
            throw new IOException(
                    "Legacy authentication cleanup changed unrelated values.");
        }
    }

    private static void assertLegacySourceUnchanged(
            Path source,
            String expectedRaw
    ) throws IOException {
        StrictYamlConfigLoader.LoadedYaml current =
                StrictYamlConfigLoader.load(source);
        if (!current.raw().equals(expectedRaw)) {
            throw new IOException(
                    "Legacy authentication source changed during migration.");
        }
    }

    private static Map<String, Object> unrelatedLeaves(
            ConfigurationSection section
    ) {
        Map<String, Object> leaves = new LinkedHashMap<>();
        for (String key : section.getKeys(true).stream().sorted().toList()) {
            if (isLegacyPath(key) || section.isConfigurationSection(key)) {
                continue;
            }
            leaves.put(key, section.get(key));
        }
        return leaves;
    }

    private static boolean isLegacyPath(String path) {
        for (String legacy : LegacyAdminAuthSnapshot.LEGACY_PATHS) {
            if (path.equals(legacy) || path.startsWith(legacy + ".")) {
                return true;
            }
        }
        return false;
    }

    private static void checkpoint(MigrationIo io, Checkpoint checkpoint)
            throws AdminAuthMigrationException {
        try {
            io.checkpoint(checkpoint);
        } catch (IOException | RuntimeException exception) {
            throw new AdminAuthMigrationException(
                    AdminAuthMigrationException.Code.DESTINATION_WRITE_FAILED);
        }
    }

    private record LoadedDestination(AdminAuthState state, String raw) {
    }
}
