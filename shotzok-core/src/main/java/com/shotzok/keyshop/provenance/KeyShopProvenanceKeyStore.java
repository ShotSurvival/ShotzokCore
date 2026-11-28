package com.shotzok.keyshop.provenance;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.UserPrincipal;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

final class KeyShopProvenanceKeyStore {
    static final String KEY_FILE_NAME = "keyshop-provenance-v1.key";
    static final String MARKER_FILE_NAME = "keyshop-provenance.established";

    private static final int SECRET_BYTES = 32;
    private static final byte[] MARKER_CONTENT =
            "shotzok-keyshop-provenance:v1\n".getBytes(StandardCharsets.US_ASCII);
    private static final SecureRandom RANDOM = new SecureRandom();

    private KeyShopProvenanceKeyStore() {
    }

    static byte[] loadOrCreate(Path requestedPrivateDirectory) throws IOException {
        if (requestedPrivateDirectory == null) {
            throw new IOException("The Keyshop private data directory is unavailable.");
        }
        Path privateDirectory = requestedPrivateDirectory.toAbsolutePath().normalize();
        boolean privateDirectoryAlreadyExisted =
                existsWithoutFollowingLinks(privateDirectory);
        preparePrivateDirectory(privateDirectory);

        Path keyFile = privateDirectory.resolve(KEY_FILE_NAME);
        Path markerFile = privateDirectory.resolve(MARKER_FILE_NAME);
        boolean keyExists = existsWithoutFollowingLinks(keyFile);
        boolean markerExists = existsWithoutFollowingLinks(markerFile);

        if (markerExists) {
            if (!keyExists) {
                throw new IOException("Established Keyshop provenance key material is missing.");
            }
            validateMarker(markerFile);
            return readEstablishedKey(keyFile);
        }
        if (keyExists) {
            throw new IOException("Unestablished Keyshop provenance key material was found.");
        }
        if (privateDirectoryAlreadyExisted) {
            throw new IOException(
                    "An existing Keyshop private-data directory has lost both provenance "
                            + "establishment files; refusing silent key rotation.");
        }

        byte[] secret = new byte[SECRET_BYTES];
        RANDOM.nextBytes(secret);
        boolean completed = false;
        try {
            atomicDurableCreate(keyFile, secret);
            atomicDurableCreate(markerFile, MARKER_CONTENT);
            completed = true;
            return secret;
        } finally {
            if (!completed) {
                Arrays.fill(secret, (byte) 0);
            }
        }
    }

    private static void preparePrivateDirectory(Path privateDirectory) throws IOException {
        if (existsWithoutFollowingLinks(privateDirectory)) {
            BasicFileAttributes attributes = Files.readAttributes(
                    privateDirectory,
                    BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS);
            if (attributes.isSymbolicLink() || !attributes.isDirectory()) {
                throw new IOException("The Keyshop private data path is not a trusted directory.");
            }
        } else {
            Path existingAncestor = privateDirectory.getParent();
            while (existingAncestor != null
                    && !existsWithoutFollowingLinks(existingAncestor)) {
                existingAncestor = existingAncestor.getParent();
            }
            if (existingAncestor == null
                    || !existingAncestor.toRealPath().equals(
                    existingAncestor.toAbsolutePath().normalize())) {
                throw new IOException(
                        "The Keyshop private data path traverses an untrusted ancestor.");
            }
            Files.createDirectories(privateDirectory);
            if (Files.isSymbolicLink(privateDirectory)) {
                throw new IOException("The Keyshop private data path cannot be a symbolic link.");
            }
        }
        Path resolvedDirectory = privateDirectory.toRealPath();
        if (!resolvedDirectory.equals(privateDirectory)) {
            throw new IOException(
                    "The Keyshop private data path traverses a symbolic link or junction.");
        }
        restrictOwnerAccess(privateDirectory, true);
    }

    private static void validateMarker(Path markerFile) throws IOException {
        requireRegularFile(markerFile, "Keyshop provenance establishment marker");
        if (Files.size(markerFile) != MARKER_CONTENT.length) {
            throw new IOException("The Keyshop provenance establishment marker is invalid.");
        }
        byte[] content = Files.readAllBytes(markerFile);
        try {
            if (!Arrays.equals(content, MARKER_CONTENT)) {
                throw new IOException("The Keyshop provenance establishment marker is invalid.");
            }
        } finally {
            Arrays.fill(content, (byte) 0);
        }
    }

    private static byte[] readEstablishedKey(Path keyFile) throws IOException {
        requireRegularFile(keyFile, "Keyshop provenance key");
        if (Files.size(keyFile) != SECRET_BYTES) {
            throw new IOException("Established Keyshop provenance key material is invalid.");
        }
        byte[] secret = Files.readAllBytes(keyFile);
        if (secret.length != SECRET_BYTES) {
            Arrays.fill(secret, (byte) 0);
            throw new IOException("Established Keyshop provenance key material is invalid.");
        }
        boolean accepted = false;
        try {
            restrictOwnerAccess(keyFile, false);
            requireRegularFile(keyFile, "Keyshop provenance key");
            if (Files.size(keyFile) != SECRET_BYTES) {
                throw new IOException("Established Keyshop provenance key material changed while reading.");
            }
            accepted = true;
            return secret;
        } finally {
            if (!accepted) {
                Arrays.fill(secret, (byte) 0);
            }
        }
    }

    private static void requireRegularFile(Path path, String description) throws IOException {
        BasicFileAttributes attributes = Files.readAttributes(
                path,
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS);
        if (attributes.isSymbolicLink() || !attributes.isRegularFile()) {
            throw new IOException(description + " is not a trusted regular file.");
        }
    }

    private static void atomicDurableCreate(Path target, byte[] content) throws IOException {
        Path directory = target.getParent();
        Path temporary = Files.createTempFile(
                directory,
                "." + target.getFileName() + ".",
                ".tmp");
        boolean moved = false;
        try {
            restrictOwnerAccess(temporary, false);
            try (FileChannel channel = FileChannel.open(
                    temporary,
                    StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer buffer = ByteBuffer.wrap(content);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException exception) {
                throw new IOException("Atomic Keyshop private-data creation is unsupported.", exception);
            }
            moved = true;
            forceDirectoryMetadata(directory);
        } finally {
            if (!moved) {
                Files.deleteIfExists(temporary);
            }
        }
    }

    private static void forceDirectoryMetadata(Path directory) throws IOException {
        if (isWindows()) {
            return;
        }
        try (FileChannel channel = FileChannel.open(directory, StandardOpenOption.READ)) {
            channel.force(true);
        }
    }

    private static void restrictOwnerAccess(Path path, boolean directory) throws IOException {
        PosixFileAttributeView posix = Files.getFileAttributeView(
                path,
                PosixFileAttributeView.class,
                LinkOption.NOFOLLOW_LINKS);
        if (posix != null) {
            Set<PosixFilePermission> permissions = directory
                    ? EnumSet.of(
                            PosixFilePermission.OWNER_READ,
                            PosixFilePermission.OWNER_WRITE,
                            PosixFilePermission.OWNER_EXECUTE)
                    : EnumSet.of(
                            PosixFilePermission.OWNER_READ,
                            PosixFilePermission.OWNER_WRITE);
            posix.setPermissions(permissions);
            return;
        }

        AclFileAttributeView acl = Files.getFileAttributeView(
                path,
                AclFileAttributeView.class,
                LinkOption.NOFOLLOW_LINKS);
        if (acl != null) {
            UserPrincipal owner = acl.getOwner();
            AclEntry.Builder ownerEntry = AclEntry.newBuilder()
                    .setType(AclEntryType.ALLOW)
                    .setPrincipal(owner)
                    .setPermissions(EnumSet.allOf(AclEntryPermission.class));
            if (directory) {
                ownerEntry.setFlags(
                        AclEntryFlag.DIRECTORY_INHERIT,
                        AclEntryFlag.FILE_INHERIT);
            }
            acl.setAcl(List.of(ownerEntry.build()));
            List<AclEntry> applied = acl.getAcl();
            if (applied.stream().noneMatch(entry ->
                    entry.type() == AclEntryType.ALLOW
                            && entry.principal().equals(owner))
                    || applied.stream().anyMatch(entry ->
                    entry.type() == AclEntryType.ALLOW
                            && !entry.principal().equals(owner))) {
                throw new IOException("Could not verify owner-only Keyshop private-data access.");
            }
            return;
        }

        if (isWindows()) {
            throw new IOException("Windows ACL support is unavailable for Keyshop private data.");
        }

        File file = path.toFile();
        boolean restricted = file.setReadable(false, false)
                && file.setWritable(false, false)
                && file.setExecutable(false, false)
                && file.setReadable(true, true)
                && file.setWritable(true, true);
        if (directory) {
            restricted &= file.setExecutable(true, true);
        }
        if (!restricted) {
            throw new IOException("Could not restrict access to Keyshop private data.");
        }
    }

    private static boolean existsWithoutFollowingLinks(Path path) {
        return Files.exists(path, LinkOption.NOFOLLOW_LINKS);
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win");
    }
}
