package com.shotzok.challenges;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.CopyOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Writes one player's Challenge snapshot without exposing a partially written YAML file.
 *
 * <p>Windows can briefly reject a replace while an antivirus, backup tool, or another
 * reader still has the destination open. Every write therefore uses its own temporary
 * file and retries only the replace step. The previous complete snapshot remains in
 * place if all attempts fail.</p>
 */
final class ChallengeDataFileWriter {
    private static final long[] RETRY_DELAYS_MILLIS = {10L, 25L, 50L, 100L};

    private final JavaPlugin plugin;
    private final Path folder;
    private final MoveOperation moveOperation;
    private final Sleeper sleeper;
    private final Object writeLock = new Object();

    ChallengeDataFileWriter(JavaPlugin plugin, Path folder) {
        this(plugin, folder, Files::move, millis -> TimeUnit.MILLISECONDS.sleep(millis));
    }

    ChallengeDataFileWriter(
            JavaPlugin plugin,
            Path folder,
            MoveOperation moveOperation,
            Sleeper sleeper
    ) {
        this.plugin = plugin;
        this.folder = folder;
        this.moveOperation = moveOperation;
        this.sleeper = sleeper;
    }

    boolean write(UUID uuid, String contents) {
        synchronized (writeLock) {
            Path temporary = null;
            try {
                Files.createDirectories(folder);
                Path target = folder.resolve(uuid + ".yml");
                temporary = Files.createTempFile(folder, uuid + ".yml.", ".tmp");
                Files.writeString(temporary, contents, StandardCharsets.UTF_8);
                replaceWithRetry(temporary, target);
                return true;
            } catch (IOException exception) {
                plugin.getLogger().severe(
                        "Could not save challenge data for "
                                + uuid
                                + " ("
                                + exception.getClass().getSimpleName()
                                + "): "
                                + exception.getMessage());
                return false;
            } finally {
                if (temporary != null) {
                    try {
                        Files.deleteIfExists(temporary);
                    } catch (IOException cleanupFailure) {
                        plugin.getLogger().warning(
                                "Could not clean temporary challenge data file "
                                        + temporary.getFileName()
                                        + ": "
                                        + cleanupFailure.getMessage());
                    }
                }
            }
        }
    }

    private void replaceWithRetry(Path temporary, Path target) throws IOException {
        IOException lastFailure = null;
        boolean atomicMove = true;
        for (int attempt = 0; attempt <= RETRY_DELAYS_MILLIS.length; attempt++) {
            try {
                if (atomicMove) {
                    try {
                        moveOperation.move(
                                temporary,
                                target,
                                StandardCopyOption.REPLACE_EXISTING,
                                StandardCopyOption.ATOMIC_MOVE);
                        return;
                    } catch (AtomicMoveNotSupportedException | AccessDeniedException exception) {
                        atomicMove = false;
                        lastFailure = exception;
                    }
                }
                moveOperation.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
                return;
            } catch (IOException exception) {
                lastFailure = exception;
            }

            if (!Files.exists(temporary) && Files.exists(target)) {
                return;
            }
            if (attempt >= RETRY_DELAYS_MILLIS.length) {
                break;
            }
            try {
                sleeper.sleep(RETRY_DELAYS_MILLIS[attempt]);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted while retrying the challenge data replace", exception);
            }
        }
        throw lastFailure == null
                ? new IOException("Challenge data replace failed without an I/O cause")
                : lastFailure;
    }

    @FunctionalInterface
    interface MoveOperation {
        Path move(Path source, Path target, CopyOption... options) throws IOException;
    }

    @FunctionalInterface
    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }
}
