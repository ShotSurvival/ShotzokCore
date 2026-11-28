package com.shotzok.adminpanel.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.shotzok.core.StrictYamlConfigLoader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PrivateFilePermissionsTest {
    @TempDir
    Path temporaryFolder;

    @Test
    void appliesOwnerOnlyPermissionsWherePlatformSupportsThem()
            throws Exception {
        Path directory = temporaryFolder.resolve("private");
        Files.createDirectory(directory);
        Path file = directory.resolve("admin-auth.yml");
        Files.writeString(file, "schema-version: 1\n");
        List<AdminAuthWarning> warnings = new ArrayList<>();
        PrivateFilePermissions permissions = new PrivateFilePermissions();

        PrivateFilePermissions.Result directoryResult =
                permissions.secureDirectory(directory, warnings::add);
        PrivateFilePermissions.Result fileResult =
                permissions.secureFile(file, warnings::add);

        PosixFileAttributeView posix = Files.getFileAttributeView(
                file,
                PosixFileAttributeView.class,
                LinkOption.NOFOLLOW_LINKS);
        AclFileAttributeView acl = Files.getFileAttributeView(
                file,
                AclFileAttributeView.class,
                LinkOption.NOFOLLOW_LINKS);
        if (posix != null) {
            assertEquals(PrivateFilePermissions.Result.APPLIED, directoryResult);
            assertEquals(PrivateFilePermissions.Result.APPLIED, fileResult);
            assertEquals(Set.of(
                            PosixFilePermission.OWNER_READ,
                            PosixFilePermission.OWNER_WRITE),
                    Files.getPosixFilePermissions(
                            file, LinkOption.NOFOLLOW_LINKS));
        } else if (acl != null) {
            assertEquals(PrivateFilePermissions.Result.APPLIED, directoryResult);
            assertEquals(PrivateFilePermissions.Result.APPLIED, fileResult);
            assertEquals(1, acl.getAcl().size());
            assertEquals(AclEntryType.ALLOW, acl.getAcl().getFirst().type());
            assertEquals(acl.getOwner(), acl.getAcl().getFirst().principal());
        } else {
            assertEquals(PrivateFilePermissions.Result.UNSUPPORTED,
                    directoryResult);
            assertEquals(PrivateFilePermissions.Result.UNSUPPORTED, fileResult);
            assertTrue(warnings.contains(
                    AdminAuthWarning.PERMISSIONS_UNSUPPORTED));
        }
    }

    @Test
    void unsafePermissionTargetProducesOnlyBoundedWarning()
            throws Exception {
        Path missing = temporaryFolder.resolve("missing.yml");
        List<AdminAuthWarning> warnings = new ArrayList<>();

        PrivateFilePermissions.Result result = new PrivateFilePermissions()
                .secureFile(missing, warnings::add);

        assertEquals(PrivateFilePermissions.Result.FAILED, result);
        assertEquals(List.of(AdminAuthWarning.PERMISSIONS_NOT_APPLIED),
                warnings);
    }

    @Test
    void unreadablePrivateFileIsRejectedWhereEnforceable() throws Exception {
        Path file = temporaryFolder.resolve("admin-auth.yml");
        Files.writeString(file, "schema-version: 1\n");
        PosixFileAttributeView posix = Files.getFileAttributeView(
                file,
                PosixFileAttributeView.class,
                LinkOption.NOFOLLOW_LINKS);
        if (posix == null) {
            return;
        }
        Set<PosixFilePermission> original = Files.getPosixFilePermissions(file);
        try {
            Files.setPosixFilePermissions(file, Set.of());
            if (Files.isReadable(file)) {
                return;
            }
            boolean rejected;
            try {
                StrictYamlConfigLoader.load(file);
                rejected = false;
            } catch (IOException exception) {
                rejected = true;
            }
            assertTrue(rejected);
        } finally {
            Files.setPosixFilePermissions(file, original);
        }
    }
}
