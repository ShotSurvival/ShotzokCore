package com.shotzok.updatebook;

import com.shotzok.core.AtomicConfigWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Remembers the last update-book edition each player has been shown, in
 * {@code data/update-book-seen.yml}.
 *
 * <p>The file is read once at startup and cached; a join only consults the
 * map. A change schedules one coalesced background write through
 * {@link AtomicConfigWriter}, so the file is always either the old or the new
 * complete snapshot. Losing a write costs a player one extra book, never
 * anything of value, which is why this is a batched cache and not a journal.
 *
 * <p>An unreadable file is never overwritten: the store keeps working in
 * memory for the session and logs the problem, so an owner can repair the
 * file instead of finding it silently replaced by a fresh one.
 */
public final class UpdateBookSeenStore {
    private static final String ROOT = "seen";
    private static final String HEADER =
            "ShotzokCore update-book read state: the last edition each player UUID was shown.\n"
                    + "Runtime data. Delete an entry to show that player the current edition again.";

    private final Path file;
    private final Logger logger;
    private final Executor writer;
    private final Map<UUID, String> seen = new ConcurrentHashMap<>();
    private final AtomicBoolean dirty = new AtomicBoolean();
    private final AtomicBoolean writeQueued = new AtomicBoolean();
    private final Object writeLock = new Object();
    private volatile boolean writable = true;

    public UpdateBookSeenStore(Path file, Logger logger, Executor writer) {
        this.file = Objects.requireNonNull(file, "file");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.writer = Objects.requireNonNull(writer, "writer");
    }

    public void load() {
        seen.clear();
        dirty.set(false);
        writable = true;
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("not a regular file");
            }
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.loadFromString(Files.readString(file, StandardCharsets.UTF_8));
            ConfigurationSection root = yaml.getConfigurationSection(ROOT);
            if (root == null) {
                return;
            }
            for (String key : root.getKeys(false)) {
                String edition = root.getString(key);
                UUID playerId = parseUuid(key);
                if (playerId != null && edition != null && !edition.isBlank()) {
                    seen.put(playerId, edition);
                }
            }
        } catch (Exception unreadable) {
            writable = false;
            seen.clear();
            logger.log(Level.WARNING,
                    "Could not read " + file.getFileName() + "; update-book read state starts "
                            + "empty for this session and the file will not be overwritten. "
                            + "Repair or remove it, then restart.",
                    unreadable);
        }
    }

    public Optional<String> seenEdition(UUID playerId) {
        return Optional.ofNullable(seen.get(Objects.requireNonNull(playerId, "playerId")));
    }

    /** Records the edition and schedules one background write if anything changed. */
    public void markSeen(UUID playerId, String edition) {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(edition, "edition");
        if (edition.equals(seen.put(playerId, edition))) {
            return;
        }
        dirty.set(true);
        if (writeQueued.compareAndSet(false, true)) {
            try {
                writer.execute(() -> {
                    writeQueued.set(false);
                    flush();
                });
            } catch (RuntimeException rejected) {
                // A scheduler that is shutting down; the disable-time flush covers it.
                writeQueued.set(false);
            }
        }
    }

    /** Writes the current snapshot when it changed. Safe from any thread. */
    public void flush() {
        synchronized (writeLock) {
            if (!writable || !dirty.compareAndSet(true, false)) {
                return;
            }
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.options().setHeader(List.of(HEADER.split("\n")));
            new TreeMap<>(seen).forEach((playerId, edition) ->
                    yaml.set(ROOT + "." + playerId, edition));
            if (!yaml.contains(ROOT)) {
                yaml.createSection(ROOT);
            }
            try {
                Files.createDirectories(file.getParent());
                AtomicConfigWriter.writeUtf8(file, yaml.saveToString());
            } catch (IOException | RuntimeException failure) {
                dirty.set(true);
                logger.log(Level.WARNING,
                        "Could not save " + file.getFileName()
                                + "; update-book read state stays in memory and is retried "
                                + "on the next change or at shutdown.",
                        failure);
            }
        }
    }

    int size() {
        return seen.size();
    }

    private static UUID parseUuid(String raw) {
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }
}
