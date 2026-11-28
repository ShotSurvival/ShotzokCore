package com.shotzok.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.CopyOption;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Objects;

/** Writes one complete config snapshot without exposing a partial target file. */
public final class AtomicConfigWriter {
    private AtomicConfigWriter() {
    }

    public static void writeUtf8(Path target, String contents) throws IOException {
        Objects.requireNonNull(contents, "contents");
        write(target, contents.getBytes(StandardCharsets.UTF_8));
    }

    public static void write(Path target, byte[] contents) throws IOException {
        write(target, contents,
                (source, destination, options) -> Files.move(
                        source, destination, options));
    }

    static void write(
            Path target,
            byte[] contents,
            MoveOperation moveOperation
    ) throws IOException {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(contents, "contents");
        Objects.requireNonNull(moveOperation, "moveOperation");

        Path normalizedTarget = target.toAbsolutePath().normalize();
        Path parent = normalizedTarget.getParent();
        if (parent == null
                || Files.isSymbolicLink(parent)
                || !Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Config target parent must be a regular directory: "
                    + normalizedTarget);
        }
        if (Files.exists(normalizedTarget, LinkOption.NOFOLLOW_LINKS)
                && (Files.isSymbolicLink(normalizedTarget)
                || !Files.isRegularFile(normalizedTarget, LinkOption.NOFOLLOW_LINKS))) {
            throw new IOException("Config target must be a regular non-symbolic file: "
                    + normalizedTarget);
        }

        byte[] stableContents = contents.clone();
        Path temporary = Files.createTempFile(
                parent,
                "." + normalizedTarget.getFileName() + "-",
                ".tmp");
        boolean moved = false;
        IOException failure = null;
        try {
            try (FileChannel channel = FileChannel.open(
                    temporary,
                    StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer buffer = ByteBuffer.wrap(stableContents);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }

            try {
                moveOperation.move(
                        temporary,
                        normalizedTarget,
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException exception) {
                moveOperation.move(
                        temporary,
                        normalizedTarget,
                        StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
            forceDirectoryBestEffort(parent);
        } catch (IOException exception) {
            failure = exception;
            throw exception;
        } finally {
            if (!moved) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException cleanupFailure) {
                    if (failure != null) {
                        failure.addSuppressed(cleanupFailure);
                    } else {
                        throw cleanupFailure;
                    }
                }
            }
        }
    }

    private static void forceDirectoryBestEffort(Path directory) {
        try (FileChannel channel = FileChannel.open(
                directory,
                StandardOpenOption.READ)) {
            channel.force(true);
        } catch (IOException | UnsupportedOperationException | SecurityException ignored) {
            // Directory fsync is not supported consistently, notably on Windows.
        }
    }

    @FunctionalInterface
    interface MoveOperation {
        void move(Path source, Path target, CopyOption... options)
                throws IOException;
    }
}
