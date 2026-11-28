package com.shotzok.adminpanel.auth;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

final class PrivateFilePermissions {
    enum Result {
        APPLIED,
        UNSUPPORTED,
        FAILED
    }

    private static final Set<PosixFilePermission> DIRECTORY_PERMISSIONS =
            Set.of(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE,
                    PosixFilePermission.OWNER_EXECUTE);
    private static final Set<PosixFilePermission> FILE_PERMISSIONS =
            Set.of(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE);

    Result secureDirectory(Path directory, AdminAuthWarningSink warnings) {
        Objects.requireNonNull(directory, "directory");
        Objects.requireNonNull(warnings, "warnings");
        return secure(directory, true, warnings);
    }

    Result secureFile(Path file, AdminAuthWarningSink warnings) {
        Objects.requireNonNull(file, "file");
        Objects.requireNonNull(warnings, "warnings");
        return secure(file, false, warnings);
    }

    private Result secure(
            Path path,
            boolean directory,
            AdminAuthWarningSink warnings
    ) {
        Path normalized = path.toAbsolutePath().normalize();
        try {
            if (Files.isSymbolicLink(normalized)
                    || (directory
                    ? !Files.isDirectory(normalized, LinkOption.NOFOLLOW_LINKS)
                    : !Files.isRegularFile(normalized, LinkOption.NOFOLLOW_LINKS))) {
                warnings.warn(AdminAuthWarning.PERMISSIONS_NOT_APPLIED);
                return Result.FAILED;
            }

            PosixFileAttributeView posix = Files.getFileAttributeView(
                    normalized,
                    PosixFileAttributeView.class,
                    LinkOption.NOFOLLOW_LINKS);
            if (posix != null) {
                Files.setPosixFilePermissions(
                        normalized,
                        directory ? DIRECTORY_PERMISSIONS : FILE_PERMISSIONS);
                return Result.APPLIED;
            }

            AclFileAttributeView acl = Files.getFileAttributeView(
                    normalized,
                    AclFileAttributeView.class,
                    LinkOption.NOFOLLOW_LINKS);
            if (acl != null) {
                AclEntry.Builder entry = AclEntry.newBuilder()
                        .setType(AclEntryType.ALLOW)
                        .setPrincipal(acl.getOwner())
                        .setPermissions(EnumSet.allOf(AclEntryPermission.class));
                if (directory) {
                    entry.setFlags(
                            AclEntryFlag.FILE_INHERIT,
                            AclEntryFlag.DIRECTORY_INHERIT);
                }
                acl.setAcl(List.of(entry.build()));
                return Result.APPLIED;
            }

            warnings.warn(AdminAuthWarning.PERMISSIONS_UNSUPPORTED);
            return Result.UNSUPPORTED;
        } catch (IOException | RuntimeException exception) {
            warnings.warn(AdminAuthWarning.PERMISSIONS_NOT_APPLIED);
            return Result.FAILED;
        }
    }
}
