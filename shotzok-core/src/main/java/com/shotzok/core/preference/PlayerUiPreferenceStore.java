package com.shotzok.core.preference;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Durable per-player UI preferences such as the Auction and Bounty sort order.
 *
 * <p>These are presentation-only choices, so this store is deliberately simple:
 * it never participates in Money, listings or any authoritative state, and
 * losing a value costs the player one click. Writes are therefore batched and
 * flushed rather than committed per keystroke, and a failed write leaves the
 * previous file intact.
 */
public final class PlayerUiPreferenceStore {
    private final Path file;
    private final Logger logger;
    private final Map<String, String> values = new ConcurrentHashMap<>();
    private final AtomicBoolean dirty = new AtomicBoolean();

    public PlayerUiPreferenceStore(Path file, Logger logger) {
        this.file = Objects.requireNonNull(file, "file");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    /** Reads the stored values, treating any failure as "no preferences yet". */
    public void load() {
        values.clear();
        dirty.set(false);
        if (!Files.isRegularFile(file)) {
            return;
        }
        try {
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.loadFromString(Files.readString(file, StandardCharsets.UTF_8));
            // Keys are "<namespace>.<uuid>", and YamlConfiguration treats the
            // dot as a path separator, so the values are stored nested. Walk
            // every path and keep the string leaves.
            for (String path : yaml.getKeys(true)) {
                if (!yaml.isString(path)) {
                    continue;
                }
                String value = yaml.getString(path);
                if (value != null && !value.isBlank()) {
                    values.put(path, value);
                }
            }
        } catch (Exception malformed) {
            logger.log(
                    Level.WARNING,
                    "Could not read " + file.getFileName()
                            + "; UI preferences start empty.",
                    malformed);
            values.clear();
        }
    }

    public <E extends Enum<E>> Optional<E> get(
            String namespace, UUID playerId, Class<E> type) {
        String raw = values.get(key(namespace, playerId));
        if (raw == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(
                    Enum.valueOf(type, raw.trim().toUpperCase(Locale.ROOT)));
        } catch (IllegalArgumentException unknownValue) {
            // An owner edit or an removed enum constant must not break the GUI.
            return Optional.empty();
        }
    }

    public void set(String namespace, UUID playerId, Enum<?> value) {
        Objects.requireNonNull(value, "value");
        String previous = values.put(key(namespace, playerId), value.name());
        if (!value.name().equals(previous)) {
            dirty.set(true);
        }
    }

    /** Writes only when something changed, replacing the file atomically. */
    public void flush() {
        if (!dirty.compareAndSet(true, false)) {
            return;
        }
        YamlConfiguration yaml = new YamlConfiguration();
        values.forEach(yaml::set);
        Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(temporary, yaml.saveToString(), StandardCharsets.UTF_8);
            try {
                Files.move(
                        temporary,
                        file,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException windowsFallback) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | RuntimeException failure) {
            // Retry on the next flush; the previous file is still valid.
            dirty.set(true);
            logger.log(
                    Level.WARNING,
                    "Could not save " + file.getFileName()
                            + "; UI preferences stay in memory.",
                    failure);
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException ignored) {
                // Nothing further to do; the temp file is harmless.
            }
        }
    }

    private static String key(String namespace, UUID playerId) {
        Objects.requireNonNull(namespace, "namespace");
        Objects.requireNonNull(playerId, "playerId");
        return namespace + "." + playerId;
    }
}
