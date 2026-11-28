package com.shotzok.economy.sell;

import java.io.DataInputStream;
import java.io.EOFException;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.zip.GZIPInputStream;

/**
 * Bounded, fail-closed read-back of the primary world's committed player NBT.
 *
 * <p>The verifier intentionally understands only enough NBT to locate the
 * exact typed BukkitValues recovery marker. It never deserializes ItemStacks
 * or invokes Bukkit APIs on its worker thread.</p>
 */
public final class PlayerDataFileDurabilityVerifier
        implements PlayerDataDurabilityVerifier {
    public static final String SALE_KEY = "shotzokcore:sell_recovery_sale";
    public static final String PHASE_KEY = "shotzokcore:sell_recovery_phase";
    public static final String MANIFEST_KEY = "shotzokcore:sell_recovery_manifest";

    private static final long MAXIMUM_COMPRESSED_BYTES = 16L * 1024L * 1024L;
    private static final long MAXIMUM_DECOMPRESSED_BYTES = 64L * 1024L * 1024L;
    private static final int MAXIMUM_DEPTH = 64;
    private static final int MAXIMUM_NODES = 1_000_000;
    private static final int MAXIMUM_COLLECTION_LENGTH = 1_000_000;
    private static final int ATTEMPTS = 4;
    private static final Duration RETRY_DELAY = Duration.ofMillis(25L);

    private final Path worldContainer;
    private final Path playerDataDirectory;
    private final Logger logger;
    private final ThreadPoolExecutor executor;
    private final AtomicBoolean closing = new AtomicBoolean();

    public PlayerDataFileDurabilityVerifier(
            Path worldContainer,
            Path playerDataDirectory,
            int queueCapacity,
            Logger logger
    ) throws IOException {
        this.logger = Objects.requireNonNull(logger, "logger");
        if (queueCapacity < 1 || queueCapacity > 100_000) {
            throw new IllegalArgumentException("Invalid playerdata verifier queue capacity.");
        }
        Path root = Objects.requireNonNull(worldContainer, "worldContainer")
                .toAbsolutePath()
                .normalize();
        Path data = Objects.requireNonNull(playerDataDirectory, "playerDataDirectory")
                .toAbsolutePath()
                .normalize();
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(root)) {
            throw new IOException(
                    "The Bukkit world container must be a non-symbolic directory.");
        }
        Path rootReal = root.toRealPath();
        Path world = data.getParent();
        if (world == null
                || !Files.isDirectory(world, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(world)) {
            throw new IOException(
                    "The primary Bukkit world folder is unavailable or symbolic.");
        }
        Path worldReal = world.toRealPath();
        if (!worldReal.startsWith(rootReal)) {
            throw new IOException(
                    "The primary Bukkit world folder escapes the world container.");
        }
        if (Files.exists(data, LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isDirectory(data, LinkOption.NOFOLLOW_LINKS)
                    || Files.isSymbolicLink(data)
                    || !data.toRealPath().startsWith(rootReal)) {
                throw new IOException(
                        "The primary playerdata folder is not a safe directory.");
            }
        }
        this.worldContainer = rootReal;
        this.playerDataDirectory = data;
        AtomicInteger sequence = new AtomicInteger();
        ThreadFactory threads = runnable -> {
            Thread thread = new Thread(
                    runnable,
                    "shotzok-playerdata-verifier-" + sequence.incrementAndGet());
            thread.setDaemon(true);
            thread.setUncaughtExceptionHandler((ignored, failure) ->
                    logger.log(
                            Level.SEVERE,
                            "Uncaught playerdata verifier failure.",
                            failure));
            return thread;
        };
        this.executor = new ThreadPoolExecutor(
                1,
                1,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(queueCapacity),
                threads,
                new ThreadPoolExecutor.AbortPolicy());
    }

    @Override
    public CompletableFuture<Result> verify(UUID playerId, Marker marker) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(marker, "marker");
        if (closing.get()) {
            return CompletableFuture.completedFuture(
                    new Result(Status.UNAVAILABLE, "PLAYERDATA_VERIFIER_CLOSING"));
        }
        CompletableFuture<Result> completion = new CompletableFuture<>();
        VerificationTask task = new VerificationTask(playerId, marker, completion);
        try {
            executor.execute(task);
        } catch (RejectedExecutionException exception) {
            completion.complete(
                    new Result(
                            Status.UNAVAILABLE,
                            "PLAYERDATA_VERIFIER_OVERLOADED"));
        }
        return completion;
    }

    @Override
    public ShutdownResult shutdown(int timeoutMillis) {
        if (timeoutMillis < 1) {
            throw new IllegalArgumentException("timeoutMillis");
        }
        closing.set(true);
        long deadline = System.nanoTime()
                + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        long gracefulMillis = Math.max(1L, timeoutMillis / 2L);
        executor.shutdown();
        boolean clean = false;
        try {
            clean = executor.awaitTermination(
                    gracefulMillis,
                    TimeUnit.MILLISECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
        List<Runnable> abandoned = clean ? List.of() : executor.shutdownNow();
        for (Runnable runnable : abandoned) {
            if (runnable instanceof VerificationTask task) {
                task.completion.complete(new Result(
                        Status.UNAVAILABLE,
                        "PLAYERDATA_VERIFIER_SHUTDOWN"));
            }
        }
        if (!clean) {
            long remainingNanos = Math.max(0L, deadline - System.nanoTime());
            try {
                clean = executor.awaitTermination(
                        remainingNanos,
                        TimeUnit.NANOSECONDS);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        }
        return new ShutdownResult(clean, abandoned.size());
    }

    private Result verifyWithRetry(UUID playerId, Marker marker) {
        for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
            try {
                Path file = safePlayerFile(playerId);
                if (hasExactMarker(file, marker)) {
                    return new Result(Status.VERIFIED, "");
                }
            } catch (IOException | RuntimeException exception) {
                if (attempt == ATTEMPTS) {
                    logger.log(
                            Level.WARNING,
                            "Could not prove the committed playerdata marker for sale "
                                    + marker.saleId() + ".",
                            exception);
                }
            }
            if (attempt < ATTEMPTS) {
                try {
                    Thread.sleep(RETRY_DELAY.toMillis());
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    return new Result(
                            Status.UNAVAILABLE,
                            "PLAYERDATA_VERIFICATION_INTERRUPTED");
                }
            }
        }
        return new Result(Status.NOT_DURABLE, "PLAYERDATA_MARKER_NOT_DURABLE");
    }

    private final class VerificationTask implements Runnable {
        private final UUID playerId;
        private final Marker marker;
        private final CompletableFuture<Result> completion;

        private VerificationTask(
                UUID playerId,
                Marker marker,
                CompletableFuture<Result> completion
        ) {
            this.playerId = playerId;
            this.marker = marker;
            this.completion = completion;
        }

        @Override
        public void run() {
            try {
                completion.complete(verifyWithRetry(playerId, marker));
            } catch (Throwable failure) {
                logger.log(
                        Level.SEVERE,
                        "Playerdata durability verification failed closed for sale "
                                + marker.saleId() + ".",
                        failure);
                completion.complete(
                        new Result(
                                Status.UNAVAILABLE,
                                "PLAYERDATA_VERIFICATION_FAILURE"));
            }
        }
    }

    private Path safePlayerFile(UUID playerId) throws IOException {
        if (!Files.isDirectory(playerDataDirectory, LinkOption.NOFOLLOW_LINKS)
                || Files.isSymbolicLink(playerDataDirectory)) {
            throw new IOException("The primary playerdata directory is unavailable.");
        }
        Path directoryReal = playerDataDirectory.toRealPath();
        if (!directoryReal.startsWith(worldContainer)) {
            throw new IOException("The primary playerdata directory escaped its root.");
        }
        Path expected = directoryReal.resolve(playerId + ".dat").normalize();
        if (!expected.getParent().equals(directoryReal)
                || Files.isSymbolicLink(expected)
                || !Files.isRegularFile(expected, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("The exact playerdata file is unavailable.");
        }
        Path real = expected.toRealPath();
        if (!real.equals(expected) || !real.startsWith(directoryReal)) {
            throw new IOException("The playerdata file is not the exact safe target.");
        }
        return real;
    }

    static boolean hasExactMarker(Path file, Marker marker) throws IOException {
        long compressedSize = Files.size(file);
        if (compressedSize <= 0L || compressedSize > MAXIMUM_COMPRESSED_BYTES) {
            throw new IOException("Playerdata compressed size is outside its bound.");
        }
        if (Files.isSymbolicLink(file)
                || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Playerdata target is not a safe regular file.");
        }
        try (InputStream raw = Files.newInputStream(file);
             GZIPInputStream gzip = new GZIPInputStream(raw);
             BoundedInputStream bounded =
                     new BoundedInputStream(gzip, MAXIMUM_DECOMPRESSED_BYTES);
             DataInputStream input = new DataInputStream(bounded)) {
            MarkerScanner scanner = new MarkerScanner(input, marker);
            boolean matches = scanner.scan();
            if (input.read() != -1) {
                throw new IOException("Trailing bytes follow the root playerdata NBT.");
            }
            return matches;
        }
    }

    private static final class MarkerScanner {
        private final DataInputStream input;
        private final Marker marker;
        private int nodes;
        private boolean bukkitValuesSeen;
        private boolean invalid;
        private int saleMatches;
        private int phaseMatches;
        private int manifestMatches;

        private MarkerScanner(DataInputStream input, Marker marker) {
            this.input = input;
            this.marker = marker;
        }

        boolean scan() throws IOException {
            int rootType = input.readUnsignedByte();
            if (rootType != 10) {
                throw new IOException("Playerdata NBT root is not a compound.");
            }
            readUtf();
            scanCompound(0, false);
            return !invalid
                    && bukkitValuesSeen
                    && saleMatches == 1
                    && phaseMatches == 1
                    && manifestMatches == 1;
        }

        private void scanCompound(int depth, boolean bukkitValues)
                throws IOException {
            requireDepth(depth);
            while (true) {
                int type = input.readUnsignedByte();
                if (type == 0) {
                    return;
                }
                countNode();
                String name = readUtf();
                boolean directBukkitValues = depth == 0
                        && name.equals("BukkitValues");
                if (directBukkitValues) {
                    if (type != 10 || bukkitValuesSeen) {
                        invalid = true;
                    }
                    bukkitValuesSeen = true;
                }
                if (bukkitValues && name.equals(marker.identityKey())) {
                    scanExpectedString(type, marker.saleId().toString(), 0);
                } else if (bukkitValues && name.equals(marker.phaseKey())) {
                    scanExpectedString(type, marker.phase(), 1);
                } else if (bukkitValues && name.equals(marker.manifestKey())) {
                    scanExpectedManifest(type);
                } else if (type == 10) {
                    scanCompound(depth + 1, directBukkitValues);
                } else {
                    skipPayload(type, depth + 1);
                }
            }
        }

        private void scanExpectedString(int type, String expected, int field)
                throws IOException {
            if (type != 8) {
                invalid = true;
                skipPayload(type, 1);
                return;
            }
            String value = readUtf();
            boolean matches = MessageDigest.isEqual(
                    value.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                    expected.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            if (field == 0) {
                saleMatches += matches ? 1 : 0;
                invalid |= !matches || saleMatches > 1;
            } else {
                phaseMatches += matches ? 1 : 0;
                invalid |= !matches || phaseMatches > 1;
            }
        }

        private void scanExpectedManifest(int type) throws IOException {
            if (type != 7) {
                invalid = true;
                skipPayload(type, 1);
                return;
            }
            int length = readLength();
            byte[] value = input.readNBytes(length);
            if (value.length != length) {
                throw new EOFException("Truncated playerdata byte array.");
            }
            boolean matches = MessageDigest.isEqual(
                    value,
                    marker.manifestSha256());
            manifestMatches += matches ? 1 : 0;
            invalid |= !matches || manifestMatches > 1;
        }

        private void skipPayload(int type, int depth) throws IOException {
            requireDepth(depth);
            switch (type) {
                case 1 -> input.readByte();
                case 2 -> input.readShort();
                case 3 -> input.readInt();
                case 4 -> input.readLong();
                case 5 -> input.readFloat();
                case 6 -> input.readDouble();
                case 7 -> skipExact(byteLength(readLength(), 1));
                case 8 -> readUtf();
                case 9 -> {
                    int elementType = input.readUnsignedByte();
                    int length = readLength();
                    if (elementType == 0 && length != 0) {
                        throw new IOException("Non-empty NBT list has END elements.");
                    }
                    for (int index = 0; index < length; index++) {
                        countNode();
                        skipPayload(elementType, depth + 1);
                    }
                }
                case 10 -> scanCompound(depth + 1, false);
                case 11 -> skipExact(byteLength(readLength(), Integer.BYTES));
                case 12 -> skipExact(byteLength(readLength(), Long.BYTES));
                default -> throw new IOException("Unknown NBT tag type: " + type);
            }
        }

        private int readLength() throws IOException {
            int length = input.readInt();
            if (length < 0 || length > MAXIMUM_COLLECTION_LENGTH) {
                throw new IOException("NBT collection length exceeds its bound.");
            }
            return length;
        }

        private int byteLength(int length, int elementBytes)
                throws IOException {
            try {
                return Math.multiplyExact(length, elementBytes);
            } catch (ArithmeticException exception) {
                throw new IOException("NBT collection size overflow.", exception);
            }
        }

        private void skipExact(int bytes) throws IOException {
            input.skipNBytes(bytes);
        }

        private String readUtf() throws IOException {
            String value = input.readUTF();
            if (value.length() > 65_535) {
                throw new IOException("NBT string exceeds its bound.");
            }
            return value;
        }

        private void countNode() throws IOException {
            nodes++;
            if (nodes > MAXIMUM_NODES) {
                throw new IOException("Playerdata NBT node count exceeds its bound.");
            }
        }

        private static void requireDepth(int depth) throws IOException {
            if (depth > MAXIMUM_DEPTH) {
                throw new IOException("Playerdata NBT nesting exceeds its bound.");
            }
        }
    }

    private static final class BoundedInputStream extends FilterInputStream {
        private final long maximum;
        private long consumed;

        private BoundedInputStream(InputStream input, long maximum) {
            super(input);
            this.maximum = maximum;
        }

        @Override
        public int read() throws IOException {
            int value = super.read();
            if (value >= 0) {
                account(1L);
            }
            return value;
        }

        @Override
        public int read(byte[] buffer, int offset, int length)
                throws IOException {
            int count = super.read(buffer, offset, length);
            if (count > 0) {
                account(count);
            }
            return count;
        }

        @Override
        public long skip(long length) throws IOException {
            long skipped = super.skip(length);
            if (skipped > 0L) {
                account(skipped);
            }
            return skipped;
        }

        private void account(long count) throws IOException {
            consumed = Math.addExact(consumed, count);
            if (consumed > maximum) {
                throw new IOException(
                        "Playerdata decompressed size exceeds its bound.");
            }
        }
    }
}
